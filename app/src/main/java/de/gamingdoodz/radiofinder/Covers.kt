package de.gamingdoodz.radiofinder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Cover zum Lied, das gerade im Radio läuft ("Künstler - Titel"), über die Deezer-Suche.
 * Gemerkt wird auch, wenn nichts gefunden wurde, damit nicht ständig neu gesucht wird.
 */
object Covers {
    class Info(val artwork: String, val title: String, val artist: String, val durMs: Long = 0L)

    private val cache = ConcurrentHashMap<String, Info>()
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val NONE = Info("", "", "", 0L)
    private val coverUrls = ConcurrentHashMap.newKeySet<String>()

    /** Ist dieses Bild ein Lied-Cover (und kein Senderlogo)? */
    fun isCover(url: String) = url in coverUrls

    /** Zusätze wie {1984}, (Remastered), [Live], "- Radio Edit" weg, damit Deezer/iTunes das Lied finden. */
    fun stripAddons(radioTitle: String) = TitleClean.strip(radioTitle)

    /** Der Sender kürzt Titel oft ("... Playhouse" statt "... Playhouse Down"): passt, wenn alle Wörter des Sender-Titels (mind. 2) im Treffer stehen und der Künstler stimmt. */
    private fun looseMatch(hitTitle: String, hitArtist: String, cleanRadio: String): Boolean {
        val rt = Scanner.words(cleanRadio.substringAfter(" - ").substringAfter(" – ").trim()).filter { it.length >= 2 }
        if (rt.size < 2) return false
        val ht = Scanner.words(hitTitle.replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ").substringBefore(" - ")).toSet()
        val kc = Scanner.normalize(cleanRadio)
        return rt.all { it in ht } && Scanner.words(hitArtist).filter { it.length >= 3 }.let { a -> a.isEmpty() || a.any { MixLogic.hasWord(kc, it) } }
    }

    private fun key(radioTitle: String) = Scanner.normalize(radioTitle)

    /** Wie get(), aber mit schon normalisiertem Titel (schnell, für große Listen). */
    fun byKey(normalized: String): Info? = cache[normalized]?.takeIf { it !== NONE }

    /** Schon bekannt? (ohne zu suchen) */
    fun get(radioTitle: String): Info? = cache[key(radioTitle)]?.takeIf { it !== NONE }

    fun known(radioTitle: String) = cache.containsKey(key(radioTitle)) || key(radioTitle) in missing

    /** Sucht das Cover (einmal pro Lied). */
    suspend fun load(radioTitle: String): Info? = withContext(Dispatchers.IO) {
        val k = key(radioTitle)
        cache[k]?.let { return@withContext it.takeIf { i -> i !== NONE } }
        if (k in missing) return@withContext null
        // Zuerst der Server: der hat das Cover meist schon für einen anderen Nutzer geholt
        val cleaned = stripAddons(radioTitle)
        val kc = key(cleaned)
        Radar.coverBlocking(cleaned)?.takeIf { it.art.isNotBlank() }?.let { c ->
            return@withContext Info(c.art, c.title.ifBlank { radioTitle.substringAfter(" - ") }, c.artist.ifBlank { radioTitle.substringBefore(" - ") }, c.durMs)
                .also { cache[k] = it; coverUrls.add(c.art) }
        }
        val artist = cleaned.substringBefore(" - ").substringBefore(" – ").trim()
        val title = cleaned.substringAfter(" - ").substringAfter(" – ").trim()
        val main = artist.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|x|&|und|and|vs\\.?)\\s+|,")).first().trim()
        val hit = (Deezer.search("$artist $title", 5).ifEmpty { if (main != artist) Deezer.search("$main $title", 5) else emptyList() })
            .let { l -> l.firstOrNull { e -> LiveIndex.Song(e).matches(kc) } ?: l.firstOrNull { e -> looseMatch(e.title, e.subtitle, cleaned) } }
        if (hit == null || hit.artwork.isBlank()) {
            // Reserve: iTunes-Suche (kostenlos), wenn Deezer kein Cover kennt
            val art = itunesCover(artist, title)
            if (art != null) Info(art, title, artist, 0L).also { cache[k] = it; coverUrls.add(art) } else { missing.add(k); null }
        }
        else Info(hit.artwork, hit.title, hit.subtitle, Deezer.durations[hit.id] ?: 0L).also { cache[k] = it; coverUrls.add(hit.artwork) }
    }

    private fun itunesCover(artist: String, title: String): String? = try {
        val text = Net.get("https://itunes.apple.com/search?entity=song&limit=3&term=" +
            java.net.URLEncoder.encode("$artist $title", "UTF-8"), 6000, 8000, 300_000)
        val arr = org.json.JSONObject(text ?: "").optJSONArray("results")
        val o = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }.firstOrNull { r ->
            val a = Scanner.normalize(r.optString("artistName")); val t = Scanner.normalize(r.optString("trackName"))
            Scanner.normalize(artist).split(" ").first().let { w -> w.length >= 3 && a.contains(w) } &&
                Scanner.normalize(title).split(" ").first().let { w -> t.contains(w) }
        }
        o?.optString("artworkUrl100")?.takeIf { it.isNotBlank() }?.replace("100x100bb", "400x400bb")
    } catch (_: Exception) { null }

    private val durCache = ConcurrentHashMap<String, Long>()

    /** Reserve für die Liedlänge, wenn Server/Deezer nichts liefern (iTunes-Suche, kostenlos). 0 = unbekannt. */
    suspend fun durationFallback(radioTitle: String): Long = withContext(Dispatchers.IO) {
        val k = key(radioTitle)
        durCache[k]?.let { return@withContext it }
        val cl = stripAddons(radioTitle)
        val artist = cl.substringBefore(" - ").substringBefore(" – ").trim()
        val title = cl.substringAfter(" - ").substringAfter(" – ").trim()
        val text = Net.get("https://itunes.apple.com/search?entity=song&limit=8&term=" +
            java.net.URLEncoder.encode("$artist $title", "UTF-8"), 6000, 8000, 300_000) ?: return@withContext 0L
        val d = runCatching {
            val arr = org.json.JSONObject(text).optJSONArray("results") ?: return@runCatching 0L
            (0 until arr.length()).asSequence().mapNotNull { arr.optJSONObject(it) }.firstOrNull { o ->
                o.optLong("trackTimeMillis") in 60_000L..900_000L &&
                    (LiveIndex.Song(Entry("", Kind.TRACK, o.optString("trackName"), o.optString("artistName"), "", "", "")).matches(key(cl)) ||
                        looseMatch(o.optString("trackName"), o.optString("artistName"), cl))
            }?.optLong("trackTimeMillis") ?: 0L
        }.getOrDefault(0L)
        durCache[k] = d
        d
    }

    /** Eintrag für einen Sender mit Lied: Cover und schöne Schreibweise, wenn bekannt. */
    fun dress(e: Entry): Entry {
        if (e.kind != Kind.STATION || e.title == e.name) return e
        val i = get(e.title) ?: return e
        return e.copy(title = "${i.artist} - ${i.title}", artwork = i.artwork)
    }
}
