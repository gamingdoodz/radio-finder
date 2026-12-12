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
        Radar.coverBlocking(radioTitle)?.let { c ->
            return@withContext if (c.art.isBlank()) { missing.add(k); null }
            else Info(c.art, c.title.ifBlank { radioTitle.substringAfter(" - ") }, c.artist.ifBlank { radioTitle.substringBefore(" - ") }, c.durMs)
                .also { cache[k] = it; coverUrls.add(c.art) }
        }
        val artist = radioTitle.substringBefore(" - ").substringBefore(" – ").trim()
        val title = radioTitle.substringAfter(" - ").substringAfter(" – ").replace(Regex("\\(.*?\\)|\\[.*?\\]"), "").trim()
        val main = artist.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|x|&|und|and|vs\\.?)\\s+|,")).first().trim()
        val hit = (Deezer.search("$artist $title", 5).ifEmpty { if (main != artist) Deezer.search("$main $title", 5) else emptyList() })
            .firstOrNull { e -> LiveIndex.Song(e).matches(k) }
        if (hit == null || hit.artwork.isBlank()) { missing.add(k); null }
        else Info(hit.artwork, hit.title, hit.subtitle, Deezer.durations[hit.id] ?: 0L).also { cache[k] = it; coverUrls.add(hit.artwork) }
    }

    private val durCache = ConcurrentHashMap<String, Long>()

    /** Reserve für die Liedlänge, wenn Server/Deezer nichts liefern (iTunes-Suche, kostenlos). 0 = unbekannt. */
    suspend fun durationFallback(radioTitle: String): Long = withContext(Dispatchers.IO) {
        val k = key(radioTitle)
        durCache[k]?.let { return@withContext it }
        val artist = radioTitle.substringBefore(" - ").substringBefore(" – ").trim()
        val title = radioTitle.substringAfter(" - ").substringAfter(" – ").replace(Regex("\\(.*?\\)|\\[.*?\\]"), "").trim()
        val text = Net.get("https://itunes.apple.com/search?entity=song&limit=8&term=" +
            java.net.URLEncoder.encode("$artist $title", "UTF-8"), 6000, 8000, 300_000) ?: return@withContext 0L
        val d = runCatching {
            val arr = org.json.JSONObject(text).optJSONArray("results") ?: return@runCatching 0L
            (0 until arr.length()).asSequence().mapNotNull { arr.optJSONObject(it) }.firstOrNull { o ->
                o.optLong("trackTimeMillis") in 60_000L..900_000L &&
                    LiveIndex.Song(Entry("", Kind.TRACK, o.optString("trackName"), o.optString("artistName"), "", "", "")).matches(k)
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
