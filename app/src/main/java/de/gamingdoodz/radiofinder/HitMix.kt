package de.gamingdoodz.radiofinder

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hit-Mix: spielt nur aktuelle Hits aus dem Radio.
 * Beobachtet viele Sender. Ist der Hit auf dem aktuellen Sender vorbei,
 * springt er zu einem Sender, auf dem gerade ein Hit angefangen hat.
 */
class HitMix(
    private val context: Context,
    private val scope: CoroutineScope,
    private val player: () -> Player?,
    private val prepareItem: (MediaItem) -> MediaItem,
    /** Ist der Player gerade wegen Werbung/Ansage stumm? Dann blendet der Mix nicht selbst ein. */
    private val muted: () -> Boolean = { false },
    /** Ziel-Lautstärke beim Einblenden (beim Wecker anfangs leise). */
    private val targetVolume: () -> Float = { 1f },
) {
    companion object {
    /** Alltagssprache für das Wechsel-Protokoll. */
    fun plainWhy(w: String): String = when {
        w == "Weiter von Hand" -> "Du hast Weiter getippt"
                w == "Daumen runter" -> "Du hast Daumen runter gegeben"
        w == "anderer Titel als erwartet" -> "Auf dem Sender lief ein anderes Lied als gedacht"
        w == "Titel ist kein Lied mehr" -> "Das Lied war vorbei, es kam Moderation oder Werbung"
        w == "Sender kaputt" -> "Der Sender lieferte keinen Ton"
        w == "Lied laut Länge vorbei" -> "Das Lied war laut Länge zu Ende"
        w == "Sprache gehört" -> "Es wurde nur gesprochen (Moderation/Werbung)"
        w == "Werbung/Ansage im Titel" -> "Der Titel sah nach Werbung oder Ansage aus"
        w.startsWith("stumm seit") || w.startsWith("insgesamt") -> "Der Sender war zu lange still"
        w == "wartet auf nächsten Hit" -> "Nichts Passendes lief, die App suchte neu"
        w == "Server: Lied vorbei" -> "Der Server meldete: Lied vorbei"
        w.startsWith("Liedende") -> "Das Lied ging zu Ende, weiter zum nächsten Hit"
        w.startsWith("Vorhören") -> "Vorgehört: " + w.substringAfter(": ").ifBlank { w }
        w == "weiter" -> "Die App wechselte von sich aus"
        else -> w
    }

        fun prefs(context: Context) = context.applicationContext.getSharedPreferences("hitmix", Context.MODE_PRIVATE)
        fun activeName(context: Context): String? = prefs(context).getString("name", null)
        fun nowPlaying(context: Context): String? = prefs(context).getString("now", null)
        /** Im Mix gibt es einen vorherigen Sender (für "Zurück" im Player). */
        fun canGoBack(context: Context) = prefs(context).getBoolean("prev", false) && activeName(context) != null
    }

    private var job: Job? = null
    private var songs: List<LiveIndex.Song> = emptyList()
    /** Bei Playlists: nur die Playlist-Lieder (haben Vorrang vor dem Ersatz-Genre). */
    private var primary: List<LiveIndex.Song> = emptyList()
    private var isPlaylist = false
    private var stations: List<Station> = emptyList()
    private var currentStationId: String? = null
    private var currentSongKey: String? = null
    private var songStartedAt = 0L
    /** Zuletzt gespielte Lieder (unveränderliche Liste: wird aus mehreren Threads gelesen). */
    @Volatile private var played: List<String> = emptyList()
    private fun addPlayed(key: String) { played = (played - key + key).takeLast(60) }

    /** Nur der Liedname ohne Künstler: dasselbe Lied von anderen Sängern (oder anders geschrieben) soll nicht gleich wieder kommen. */
    @Volatile private var playedNames: List<String> = emptyList()
    private fun nameOnly(title: String): String = Scanner.normalize(title.substringAfter(" - ", title).substringBefore(" (").trim())
    private fun addPlayedName(title: String) { val n = nameOnly(title); if (n.length >= 4) playedNames = (playedNames - n + n).takeLast(12) }

    /**
     * Wirklich etwas Neues? Nie derselbe Sender (auch nicht in anderer Qualität, "1LIVE" / "1LIVE AAC") und nie
     * das Lied, das gerade lief (auch anders geschrieben). Die letzten Lieder auch dann nicht, wenn Wiederholungen
     * ausnahmsweise erlaubt sind (sonst kam beim Weiterschalten oft dasselbe Lied wieder).
     */
    private fun isNew(n: LiveIndex.Now, allowRepeats: Boolean): Boolean {
        if (n.station.id == currentStationId) return false
        val cur = currentStation
        if (cur != null && MixLogic.stationBaseName(cur.name) == MixLogic.stationBaseName(n.station.name)) return false
        switchedTitle?.let { if (MixLogic.sameSong(n.normalized, it)) return false }
        // Auch im Notfall nicht nach ein paar Liedern dasselbe wieder (gut 1,5 Stunden Ruhe vor Wiederholungen)
        val recent = if (allowRepeats) played.takeLast(30) else played
        if (nameOnly(n.title).let { it.length >= 4 && it in playedNames.takeLast(8) }) return false
        return recent.none { it == n.normalized || MixLogic.sameSong(n.normalized, it) }
    }

    val isActive get() = job?.isActive == true

    /** Genre-Mix (z. B. Weihnachten): jede Musik auf passenden Sendern zählt, nicht nur eine feste Liste. */
    private var genreIds: Set<String> = emptySet()
    private var artistNames: List<String> = emptyList()
    /** Wörter der Künstlernamen (einmal beim Start berechnet statt bei jeder Suche). */
    private var artistWords: List<List<String>> = emptyList()
    /** Themen-Mix (Weihnachten, Kinder): nur passende Lieder, keine "ähnlichen" Künstler oder Zufallsmusik. */
    private var strict = false
    /** Mix auf eine Zeit ausgelegt (80er, 90er, Oldies …): aktuelle Chart-Hits nicht bevorzugen. */
    private var eraMix = false
    /** Wörter, an denen man ein Themen-Lied im Titel erkennt (z. B. "Christmas"). */
    private var themeWords: Regex? = null
    private var themeOnly = false
    private var kidsMix = false
    /** Gleiche Idee für alle anderen Mixe: hängt der Mix seit 15 s auf einem gesperrten Sender (Sprache/Werbung) ohne passenden Hit, lieber irgendein bekannter Hit als minutenlang Sprache. */
    private val rescue: Boolean get() {
        if (!waitingForNext) return false
        val id = currentStationId ?: return false
        val b = talkBan[id] ?: return false
        return System.currentTimeMillis() - b in 15_000L..10 * 60_000L
    }
    /** Themen-Mixe (Weihnachten/Kinder) bleiben immer beim Thema, nie ein fremdes Lied als Ersatz. */
    private val relaxTheme = false
    /** Titel, der beim Umschalten lief – ändert er sich, ist das Lied vorbei. */
    private var switchedTitle: String? = null
    /** Mix mit fester Richtung (Rock, Schlager, Künstler, Playlist …): nie "irgendeine Musik" als Ersatz. */
    private var focused = false
    /** Nur die eigene Senderliste verwenden (Lieblingssender-Mix oder ohne Server). */
    private var onlyListed = true
    private var favOnly = false
    /** Server fiel während des Mix aus: eigene Senderliste einmal erweitert. */
    private var widened = false

    /**
     * Zählt jeden Start und jeden Stopp hoch. Alles, was nach einer Wartezeit (Netz, Hintergrund-Suche)
     * weitermacht, prüft damit, ob es noch zum laufenden Mix gehört – sonst würde ein gestoppter
     * oder ersetzter Mix von selbst wieder umschalten (Stopp bleibt Stopp).
     */
    private var gen = 0

    /** Startet den Hit-Mix und gibt den ersten Sender zurück (oder null, wenn gerade nichts passt oder inzwischen gestoppt wurde). */
    suspend fun start(genreKey: String?): MediaItem? {
        stop()
        val myGen = gen
        fun stale() = gen != myGen
        // "artist:<id>:<Name>" = nur Lieder eines Künstlers
        val artist = genreKey?.takeIf { it.startsWith("artist:") }?.split(":", limit = 3)
        val plKey = genreKey?.takeIf { it.startsWith("pl:") || it.startsWith("my:") }
        // Playlists: passendes Genre als Ersatz, wenn gerade kein Playlist-Lied läuft
        val genre = Genres.all.firstOrNull { it.key == genreKey }
            ?: plKey?.let { k -> Playlists.genreFor(k.substring(3), Playlists.nameFor(k.substring(3))) }?.let { g -> Genres.all.firstOrNull { it.key == g } }
        val favMix = genreKey == "favs"
        val chartsMix = genreKey == "radiocharts"
        val similarTo = genreKey?.takeIf { it.startsWith("similar:") }?.removePrefix("similar:")
        // "Mehr wie" ein Weihnachtslied: Thema geht vor Ähnlichkeit, es bleibt bei Weihnachtsliedern
        val xmasSeed = similarTo != null && MixLogic.isXmasSong(similarTo)
        val playlist = genreKey?.takeIf { it.startsWith("pl:") }?.removePrefix("pl:")
        val myList = genreKey?.takeIf { it.startsWith("my:") }?.removePrefix("my:")
        val name = when {
            genreKey == "mine" -> "Mein Mix"
            favMix -> "Lieblingssender"
            chartsMix -> "Meistgespielt im Radio"
            playlist == "community" -> "Beliebt bei Hitradar-Hörern"
            playlist != null -> Playlists.nameFor(playlist)
            myList != null -> myList
            similarTo != null -> "Mehr wie „${similarTo.substringAfter(" - ").substringAfter(" – ").take(24)}“"
            else -> artist?.getOrNull(2) ?: genre?.name ?: "Deutsche Charts"
        }
        Radar.fast = true
        scope.launch { Radar.charts() }
        // Nur feste Schlüssel zählen (keine eigenen Playlist-Namen)
        (genre?.key ?: playlist?.takeIf { p -> Playlists.curated.any { it.second == p } }?.let { "pl:$it" }
            ?: genreKey?.takeIf { it == "radiocharts" || it == "mine" } ?: if (genreKey == null) "charts" else null)
            ?.let { Radar.event("mix", it) }
        prefs(context).edit().putString("name", name).putString("now", "Suche Hits…").apply()

        // Playlist-Lieder nur einmal holen (vorher zweimal: kam beim zweiten Mal nichts, galt das ganze Genre als Playlist)
        val special = playlist == "rising" || playlist == "radiocharts" || playlist == "community"
        // Lieblingssender-Mix: nur die eigenen Favoriten-Sender
        val favStations = if (favMix) Favorites.all(context).filter { it.kind == Kind.STATION }
            .map { Station(it.id.removePrefix("st:"), it.name, it.url, it.artwork, false) } else emptyList()
        // Alles gleichzeitig laden statt nacheinander (Lieder, Genre-Sender, Server-Abgleich): Start dauert so
        // nur so lange wie die langsamste Abfrage, nicht so lange wie alle zusammen
        val (listSongs, hits, genreStations) = coroutineScope {
        val syncJob = async { Radar.sync() }
        val stationsJob = async { if (favMix) favStations else genreStationsFor(genre) }
        val listSongs: List<Entry> = when {
            special -> emptyList()
            playlist != null -> Deezer.playlistByName(playlist)
            myList != null -> Playlists.get(context, myList)
            else -> emptyList()
        }

        // Hängt eine Quelle (Deezer/Server langsam), nicht ewig "Suche Hits…" zeigen: nach 20 s mit dem weitermachen, was da ist
        val hits: List<Entry> = withTimeoutOrNull(20_000) { when {
            genreKey == "mine" -> mySongs()
            playlist == "rising" || playlist == "radiocharts" ->
                (if (playlist == "rising") Radar.rising() else Radar.charts().map { it.first }).map { t ->
                    val a = t.substringBefore(" - ").substringBefore(" – ").trim()
                    val ti = t.substringAfter(" - ").substringAfter(" – ").trim()
                    Entry("cm:" + t.hashCode(), Kind.TRACK, ti, a, "", "", ti)
                }.ifEmpty { Deezer.topGermany(100) }
            playlist == "community" -> Radar.popular()?.songs.orEmpty().map { t ->
                val a = t.substringBefore(" - ").substringBefore(" – ").trim()
                val ti = t.substringAfter(" - ").substringAfter(" – ").trim()
                Entry("cm:" + t.hashCode(), Kind.TRACK, ti, a, "", "", ti)
            }.ifEmpty { Deezer.topGermany(100) }
            playlist != null -> listSongs + genreHits(genre)
            myList != null -> listSongs + genreHits(genre)
            similarTo != null -> {
                // Ähnliche Lieder vom Server + weitere Lieder desselben Künstlers
                val artist = similarTo.substringBefore(" - ").substringBefore(" – ").trim()
                val sim = Radar.similar(similarTo).map { t ->
                    val a = t.substringBefore(" - ").substringBefore(" – ").trim()
                    val ti = t.substringAfter(" - ").substringAfter(" – ").trim()
                    Entry("sm:" + t.hashCode(), Kind.TRACK, ti, a, "", "", ti)
                }
                val own = Deezer.artist(artist)?.let { Deezer.artistTop(it.id).take(10) }.orEmpty()
                (sim + own).ifEmpty { Deezer.topGermany(100) }
            }
            chartsMix -> Radar.charts().take(60).map { (t, _) ->
                val artist = t.substringBefore(" - ").substringBefore(" – ").trim()
                val title = t.substringAfter(" - ").substringAfter(" – ").trim()
                Entry("rc:" + t.hashCode(), Kind.TRACK, title, artist, "", "", title)
            }.ifEmpty { Deezer.topGermany(100) }
            artist != null -> Deezer.artistTop(artist.getOrNull(1)?.toLongOrNull() ?: 0L)
            genre?.key == "kids" -> Deezer.kidsHits()
            genre?.playlist != null -> Deezer.playlistByName(genre.playlist)
            // Nur die Charts der Richtung (vorher kamen die deutschen Pop-Charts dazu: Pop im Rock-Mix)
            genre?.deezerGenre != null && genre.deezerGenre != 0 ->
                Deezer.genreChart(genre.deezerGenre, 100).let { if (MixLogic.chartsBelongTo(genre.key)) it + Deezer.topGermany(50) else it }
                    .ifEmpty { if (MixLogic.chartsBelongTo(genre.key)) Deezer.topGermany(100) else emptyList() }
            else -> Deezer.topGermany(100)
        } } ?: emptyList()
        withTimeoutOrNull(10_000) { syncJob.await() }
        Triple(listSongs, hits, withTimeoutOrNull(10_000) { stationsJob.await() } ?: emptyList())
        }
        if (stale()) return null
        val newSongs = hits.distinctBy { it.id }.map { LiveIndex.Song(it) }.filter { it.key.isNotBlank() }
        val newIsPlaylist = playlist != null || myList != null
        val newPrimary = if (newIsPlaylist) {
            val own = listSongs.mapTo(HashSet()) { it.id }
            newSongs.filter { it.entry.id in own }.ifEmpty { newSongs }
        } else newSongs

        // Mit Server: alle laufenden Sender kommen infrage (kein Laden langer Senderlisten nötig).
        // Ohne Server: eine Auswahl, die die App selbst abfragen kann.
        val newStations = when {
            favMix -> favStations
            Radar.ok -> genreStations
            else -> {
                val base = try { StationRepository.load(context, big = false) } catch (_: Exception) { emptyList() }
                val extra = genreStations + StationRepository.byTag("charts")
                val wifi = Net.isUnmetered(context)
                val big = if (wifi) (try { StationRepository.load(context, big = true) } catch (_: Exception) { emptyList() }) else emptyList()
                (extra + base + big).distinctBy { it.id }.take(if (wifi) 700 else 220)
            }
        }
        // Inzwischen gestoppt oder ein anderer Mix gestartet: nichts übernehmen
        if (stale()) return null

        // Erst jetzt alles auf einmal übernehmen (ein überholter Start überschreibt so nichts mehr)
        songs = newSongs
        isPlaylist = newIsPlaylist
        primary = newPrimary
        // Künstler aus der Hitliste: für "ähnliche" Treffer, wenn gerade kein Listen-Song läuft
        artistNames = hits.map { it.subtitle.split(Regex("[,&]| feat| x ")).first().trim() }
            .filter { it.length >= 3 }.distinct()
        artistWords = artistNames.map { Scanner.words(it) }.filter { it.isNotEmpty() }
        genreIds = genreStations.map { it.id }.toSet()
        strict = genre?.key == "xmas" || xmasSeed || genre?.key == "kids"
        focused = strict || MixLogic.focused(genreKey)
        eraMix = genre?.key in setOf("80s", "90s", "2000s", "oldies", "rockclassics", "classic", "jazz") ||
            (newIsPlaylist && Regex("(?i)\\b(19)?[5-9]0(er|s)\\b|oldie|klassiker|classic|retro|kult").containsMatchIn(name))
        themeOnly = genre?.key == "xmas" || xmasSeed || genre?.key == "kids"
        kidsMix = genre?.key == "kids"
        themeWords = if (genre?.key == "kids")
            Regex("(?i)kinderlied|kinder lied|zuckowski|sommerland|deine freunde|volker rosin|jöcker|lichterkinder|bibi blocksberg|bibi und tina|benjamin blümchen|schlümpfe|biene maja|pippi|kikaninchen|sternschnuppe|frederik vahle|paw patrol|sandmännchen|die maus|kinderdisco|" +
                "kinderlieder superstar|kinderlieder-?bande|bummi|sing ?kinderlieder|toggolino|" +
                "eiskönigin|lass jetzt los|vaiana|encanto|könig der löwen|dschungelbuch|probier'?s mal mit gemütlichkeit|arielle|" +
                "feuerwehrmann sam|peppa|bob der baumeister|conni|janosch|tigerente|sendung mit der maus|löwenzahn|pumuckl|" +
                "räuber hotzenplotz|wickie|alfred j|grüffelo|regenbogenfisch|bobo siebenschläfer|leo lausemaus|" +
                "baby shark|old macdonald|wheels on the bus|twinkle twinkle|head shoulders|itsy bitsy|five little|" +
                "alle meine entchen|hänschen klein|kuckuck|fuchs du hast|backe backe kuchen|häschen in der grube|ein vogel wollte|" +
                "der mond ist aufgegangen|guten abend gut' nacht|weißt du wieviel|schlaf kindlein|bruder jakob|hoch auf dem gelben|" +
                "die vogelhochzeit|ich bin ein musikante|meine oma fährt|das lied über mich|tschu tschu wa|der gorilla mit der|" +
                "hey hey wickie|aramsamsam|laurentia|jetzt fahrn wir|in der weihnachtsbäckerei|lasst uns froh|kindergarten")
        else if (genre?.key == "xmas" || xmasSeed)
            Regex("(?i)christmas|xmas|weihnacht|santa claus|jingle bell|noel|navidad|rudolph|sleigh|mistletoe|let it snow|snowman|winter wonderland|silent night|stille nacht|tannenbaum|advent|nikolaus|lebkuchen|schneeflöckchen|leise rieselt|kling glöckchen|feliz navidad|little drummer|frosty")
        else null
        favOnly = favMix
        onlyListed = favMix || !Radar.ok
        stations = newStations
        widened = false
        logNote("Mix gestartet: $name, ${if (newIsPlaylist) "Playlist" else "Stil/Sender"}, ${newSongs.size} Lieder, ${newStations.size} Sender, ${if (strict) "streng" else "offen"}${if (themeOnly) ", nur Thema" else ""}")

        // Ohne Server kann das Abfragen vieler Sender dauern: nicht ewig auf den Start warten
        withTimeoutOrNull(12_000) { poll(force = true, maxAge = if (LiveIndex.fresh().size >= 100) 20_000L else 0L) }   // frische Liste (<20 s) reicht: sofort loslegen
        val found = withContext(Dispatchers.Default) {
            // Auch bei Themen-Mixen (Weihnachten, Kinder) Lieder mit unbekanntem Anfang nehmen, statt gar nichts zu spielen.
            // Zufallsmusik gibt es bei ihnen trotzdem nicht (fromAny ist bei strict aus).
            choose() ?: choose(allowRepeats = true) ?: choose(allowRepeats = true, anyMusic = true) ?: ranked(true, true, 1, relaxed = true).firstOrNull()
        }
        if (stale()) return null
        // Nichts Passendes gefunden: bei einem Mix mit fester Richtung einen Sender dieser Richtung spielen
        // (vorher kam irgendein Musiksender, z. B. Pop im Rock-Mix), bis woanders ein passendes Lied anfängt
        // Künstler-Mix, gerade kein Lied von ihm: Sender der gleichen Richtung (z. B. Hip-Hop), sonst ähnliches Lied
        var bridge: MediaItem? = null
        if (found == null && artist != null) {
            val nm = artist.getOrNull(2).orEmpty()
            val dg = Deezer.artistGenre(artist.getOrNull(1)?.toLongOrNull() ?: 0L)
            val g = dg?.let { id -> Genres.all.firstOrNull { it.deezerGenre == id && it.key != "charts" } }
            if (g != null) bridge = genreFallback(genreStationsFor(g))
            if (bridge == null) bridge = similarBridge(nm, hits)
            if (bridge != null) prefs(context).edit().putString("now", "Gerade kein $nm – ähnliche Musik läuft, ich schalte um, sobald $nm kommt").apply()
        }
        val first = found?.let { commit(it) } ?: bridge ?: if (focused) genreFallback(genreStations) ?: artistFallback() else null
        switchedAt = System.currentTimeMillis(); confirmed = false
        // Nichts gefunden: solange läuft ein Ersatz-Sender, der Mix springt um, sobald ein passender Hit anfängt
        waitingForNext = found == null
        if (first == null) prefs(context).edit().putString("now", "Gerade läuft kein passender Hit – ich warte auf den nächsten").apply()
        job = scope.launch { delay(3_000); if (gen == myGen) refreshQueue(); loop(myGen) }
        return first?.let { prepareItem(it) }
    }

    /** Sender der Richtung als Ersatz: am liebsten einer, auf dem gerade Musik läuft. */
    private fun genreFallback(all: List<Station>): MediaItem? {
        // Sprecher-/Nachrichtensender und Sender mit oft erkannter Werbung nie als Notlösung (Handwerker Radio: 91 s Sprache im Test)
        val list = all.filter { !MixLogic.isTalkStation(it.tags, it.name) && !banned(it.id) && !adBad(it.id) && adScore(it.id) < 3 && !Radar.talking(it.id) }
        if (list.isEmpty()) return null
        val tNow = System.currentTimeMillis()
        // Nur Sender, deren Lied wirklich noch laufen kann (nicht veraltet, nicht schon vorbei laut Länge): sonst springt Weiter
        // immer wieder auf Sender mit stehendem Titel (Sendung "FM4 Zimmerservice" mit altem Lied)
        val withMusic = list.firstOrNull { st -> LiveIndex.get(st.id)?.let {
            LiveIndex.isMusic(it.title) && !LiveIndex.endingSoon(it, tNow) && tNow - it.time < 4 * 60_000L && !Ads.likely(context, st.id, st.url) } == true }
        val st = (withMusic ?: list.firstOrNull { !Ads.likely(context, it.id, it.url) } ?: list.first())
            .takeIf { !Cast.active || Cast.isHttps(it.url) } ?: list.firstOrNull { Cast.isHttps(it.url) } ?: return null
        val now = LiveIndex.get(st.id)
        currentStation = st
        currentStationId = st.id
        switchedTitle = now?.normalized
        currentSongKey = now?.normalized
        songStartedAt = now?.let { startOf(it) } ?: System.currentTimeMillis()
        val song = now?.title?.takeIf { LiveIndex.isMusic(it) }
        prefs(context).edit().putString("now", "${st.name} · ich springe, sobald woanders ein passendes Lied anfängt").apply()
        return st.toEntry(song).toMediaItem()
    }

    /** Künstler-Mix, gerade kein Lied des Künstlers im Radio: ein ähnliches Lied als Überbrückung (statt irgendwelcher Charts). */
    private suspend fun similarBridge(name: String, hits: List<Entry>): MediaItem? {
        val top = hits.firstOrNull()?.title ?: return null
        val sim = Radar.similar("$name - $top").take(30)
        val n = withContext(Dispatchers.Default) {
            sim.map { t ->
                val a = t.substringBefore(" - ").substringBefore(" – ").trim()
                val ti = t.substringAfter(" - ").substringAfter(" – ").trim()
                LiveIndex.Song(Entry("sm:" + t.hashCode(), Kind.TRACK, ti, a, "", "", ti))
            }.flatMap { LiveIndex.matching(it) }
                .filter { LiveIndex.isMusic(it.title) && !LiveIndex.endingSoon(it) && LiveIndex.sinceKnown(it) }
                .maxByOrNull { it.since }
        } ?: return null
        return genreFallback(listOf(n.station))
    }

    /** Künstler-/Ähnlich-Mix ohne passendes Genre: ein Sender, auf dem gerade etwas von diesen Künstlern läuft. */
    private fun artistFallback(): MediaItem? {
        if (artistWords.isEmpty()) return null
        val n = LiveIndex.fresh().filter { n ->
            LiveIndex.isMusic(n.title) && MixLogic.artistOf(n.title).let { a -> artistWords.any { w -> w.all { MixLogic.hasWord(a, it) } } }
        }.maxByOrNull { it.since } ?: return null
        return genreFallback(listOf(n.station))
    }

    /** Passende Sender zum Genre (Tags geprüft: kein Hit-Sender im Rock-Mix; Weihnachten/Kinder mit eigenen Listen). */
    private suspend fun genreStationsFor(genre: Genre?): List<Station> = StationRepository.forGenre(context, genre)

    /** Hits eines Genres (für Playlists als Ersatz hinten angehängt). */
    private suspend fun genreHits(g: Genre?): List<Entry> = when {
        g == null || g.key == "charts" -> Deezer.topGermany(100)
        g.key == "kids" -> Deezer.kidsHits()
        g.playlist != null -> Deezer.playlistByName(g.playlist)
        g.deezerGenre != null && g.deezerGenre != 0 -> Deezer.genreChart(g.deezerGenre, 50)
        // Ersatz-Genre ohne eigene Liste (z. B. Schlager-Playlist): keine fremden Pop-Charts untermischen
        MixLogic.focused(g.key) -> emptyList()
        else -> Deezer.topGermany(100)
    }

    /**
     * "Mein Mix": Lieder, die du im Radio gehört oder als Favorit hast,
     * dazu die Top-Lieder deiner meistgehörten Künstler.
     */
    private suspend fun mySongs(): List<Entry> {
        val heard = Heard.all(context).map { h ->
            val artist = h.title.substringBefore(" - ").substringBefore(" – ").trim()
            val title = h.title.substringAfter(" - ").substringAfter(" – ").trim()
            Entry("hd:" + h.title.hashCode(), Kind.TRACK, title, artist, "", "", title)
        }
        val favTracks = (Favorites.all(context) + Recent.all(context)).filter { it.kind == Kind.TRACK }
        val topArtists = heard.groupingBy { it.subtitle.lowercase() }.eachCount()
            .entries.sortedByDescending { it.value }.take(4).map { it.key }
        val artistSongs = topArtists.flatMap { a -> Deezer.artist(a)?.let { Deezer.artistTop(it.id).take(15) }.orEmpty() }
        // Was Sender oft zusammen mit deinen meistgehörten Liedern spielen
        val similar = Heard.all(context).take(3).flatMap { h -> Radar.similar(h.title).take(10) }.map { t ->
            val a = t.substringBefore(" - ").substringBefore(" – ").trim()
            val ti = t.substringAfter(" - ").substringAfter(" – ").trim()
            Entry("sm:" + t.hashCode(), Kind.TRACK, ti, a, "", "", ti)
        }
        // Daumen hoch: Lieder doppelt vorn, dazu die Top-Lieder dieser Künstler
        val liked = Likes.all(context).takeLast(40).map { t ->
            val artist = t.substringBefore(" - ").substringBefore(" – ").trim()
            val title = t.substringAfter(" - ").substringAfter(" – ").trim()
            Entry("lk:" + t.hashCode(), Kind.TRACK, title, artist, "", "", title)
        }
        val likedArtistSongs = liked.map { it.subtitle }.filter { it.isNotBlank() }.distinct().takeLast(3)
            .flatMap { a -> Deezer.artist(a)?.let { Deezer.artistTop(it.id).take(10) }.orEmpty() }
        val all = liked + liked + likedArtistSongs + heard + favTracks + artistSongs + similar
        return if (all.size < 5) Deezer.topGermany(100) + all else all
    }

    fun stop() {
        gen++
        Radar.fast = false
        val wasActive = job?.isActive == true
        job?.cancel()
        job = null
        // Eingereihte "Als Nächstes"-Sender wieder entfernen
        if (wasActive) try {
            player()?.let { p -> if (p.mediaItemCount > p.currentMediaItemIndex + 1) p.removeMediaItems(p.currentMediaItemIndex + 1, p.mediaItemCount) }
        } catch (_: Exception) {}
        queued = emptyMap()
        prefs(context).edit().remove("nextup").apply()
        candidate = null
        currentStationId = null
        currentSongKey = null
        switchedAt = 0L
        switchedTitle = null
        confirmed = false
        lastLocal = 0L
        songStartedAt = 0L
        waitingForNext = false
        autoSwitches.clear()
        endTimer?.cancel(); endTimer = null
        history.clear(); currentStation = null
        fadeJob?.cancel(); fadeJob = null
        prefs(context).edit().remove("name").remove("now").remove("prev").apply()
    }

    var waitingForNext = false; private set

    /** Sofort zum nächsten Hit springen. Gibt false zurück, wenn wirklich nichts Passendes läuft. */
    suspend fun next(): Boolean {
        val g = gen
        logSwitch("Weiter von Hand")
        if (TestLog.on(context)) TestLog.add(context, "NUTZER ${TestLog.stamp()} Weiter (Lied ${NowSong.elapsed() / 1000} s von ${if (NowSong.known()) NowSong.durMs / 1000 else -1} s auf ${currentStation?.name})")
        // Sofort: vorbereiteten Kandidaten nehmen bzw. aus dem vorhandenen Stand wählen (kein Warten aufs Netz)
        var pick = withContext(Dispatchers.Default) {
            takeCandidate() ?: choose() ?: choose(allowRepeats = true) ?: choose(allowRepeats = true, anyMusic = true) ?: ranked(true, true, 1, relaxed = true).firstOrNull()
        }
        // Von Hand "Weiter": nicht vorgehörter Sender? Erst 3 s stumm hineinhören (altes Lied läuft weiter), Werbung/Sprache -> nächster (max. 2x)
        var tries = 0
        while (tries < 2 && !Cast.active && g == gen) {
            val cur = pick ?: break
            val id = cur.now.station.id
            if (System.currentTimeMillis() - (probed[id] ?: 0L) < 90_000L) break
            val st = withTimeoutOrNull(6_000) { SoundProbe(context).listen(cur.now.station.url) { Radar.reportSeen(id, it) } } ?: SoundSense.State.UNKNOWN
            probed[id] = System.currentTimeMillis(); if (probed.size > 100) probed.clear()
            if (st != SoundSense.State.TALK) break
            adBad[id] = System.currentTimeMillis(); ban(id); addAdScore(id)
            logSwitch("Vorhören bei Weiter: Sprache auf ${cur.now.station.name}")
            tries++
            pick = withContext(Dispatchers.Default) { choose() ?: choose(allowRepeats = true) ?: pick }
        }
        val item = pick?.takeIf { g == gen }?.let { commit(it) } ?: run {
            if (g != gen) return false
            // Gar nichts im Speicher: dann doch kurz nachsehen
            if (withTimeoutOrNull(5_000) { Radar.sync(force = true) } != true) {
                val priority = (stations.filter { it.id in genreIds } + stations).distinctBy { it.id }.take(40)
                withTimeoutOrNull(4_000) { LiveIndex.refresh(priority, maxAgeMs = 10_000L) }
            }
            withContext(Dispatchers.Default) { choose(allowRepeats = true) ?: choose(allowRepeats = true, anyMusic = true) ?: ranked(true, true, 1, relaxed = true).firstOrNull() }
                ?.takeIf { g == gen }?.let { commit(it) }
        }
        // Während der Suche gestoppt oder ein anderer Mix gestartet: nichts mehr umschalten
        if (g != gen) return false
        // Im Hintergrund frische Daten für den nächsten Sprung
        scope.launch { Radar.sync(force = true) }
        if (item == null) {
            waitingForNext = true
            if (TestLog.on(context)) TestLog.add(context, "DIAG kein Kandidat: " + diagCounts())
            noteOnce("kk-" + System.currentTimeMillis() / 60_000L, "Kein Hit gefunden | " + diagCounts())
            // Weiter soll immer weiterschalten: dann wenigstens ein anderer Sender dieser Richtung (Mix springt weiter, sobald ein Hit anfängt)
            val cur = currentStation
            val others = stations.filter { st -> st.id in genreIds && st.id != currentStationId &&
                (cur == null || MixLogic.stationBaseName(st.name) != MixLogic.stationBaseName(cur.name)) }.shuffled()
            if (cur != null && others.isNotEmpty()) { rememberPast(cur); history.addLast(cur); while (history.size > 20) history.removeFirst() }
            val alt = genreFallback(others)
            if (alt != null) {
                prefs(context).edit().putBoolean("prev", history.isNotEmpty()).apply()
                switchedAt = System.currentTimeMillis(); confirmed = false
                switchTo(alt)
                return true
            }
            if (cur != null && others.isNotEmpty()) history.removeLastOrNull()
            prefs(context).edit().putString("now", "Gerade läuft kein anderer Hit – ich springe, sobald einer anfängt").apply()
            return false
        }
        waitingForNext = false
        switchTo(item)
        return true
    }

    /** Zeitpunkt des letzten Umschaltens und ob der erwartete Titel im Stream bestätigt wurde. */
    private var switchedAt = 0L
    private var confirmed = false
    private var lastLocal = 0L
    @Volatile private var candidate: Pair<Long, Choice>? = null

    /** Titel aus dem Stream des laufenden Senders (kommt genau dann, wenn er sich ändert). */
    suspend fun onStreamTitle(stationId: String, title: String, music: Boolean) {
        if (stationId != currentStationId || job?.isActive != true) return
        val g = gen
        // Pausiert/gestoppt: nie von selbst umschalten (Stopp bleibt Stopp)
        if (player()?.let { it.playWhenReady && it.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE } != true) return
        val now = System.currentTimeMillis()
        lastLocal = now
        val norm = Scanner.normalize(title)
        val sinceSwitch = now - switchedAt
        // Diagnose: Sender schickt etwas, das kein Lied ist (z. B. Sendername, Werbung, Ansage) – je Sender höchstens alle 10 Min.
        if (!music && title.isNotBlank() && now - (oddTitleAt[stationId] ?: 0L) > 600_000L) {
            oddTitleAt[stationId] = now; if (oddTitleAt.size > 100) oddTitleAt.clear()
            logNote("Kein Lied als Titel verworfen: ${LiveIndex.get(stationId)?.station?.name ?: stationId} schickt \"${title.take(80)}\"")
        }
        // Daumen runter für dieses Lied/diesen Künstler: gleich weiter
        if (music && Dislikes.isDisliked(context, title)) { switchNow(force = true, why = "Daumen runter"); return }
        if (music && (switchedTitle == null || sameSong(norm, switchedTitle))) {
            // Läuft wie erwartet
            switchedTitle = norm; confirmed = true; waitingForNext = false
            return
        }
        if (music && !confirmed && sinceSwitch < 25_000 && !strict && (!focused || fitsTitle(norm, stationId))) {
            // Erster Titel nach dem Umschalten ist ein anderes Lied als erwartet: nicht gleich wieder springen.
            // Bei Mixen mit fester Richtung nur, wenn es passt (sonst nach der Sprungbremse weiter, statt falscher Musik)
            switchedTitle = norm; confirmed = true; waitingForNext = false
            currentSongKey = norm; addPlayed(norm)
            prefs(context).edit().putString("now", Text.clean(title)).apply()
            return
        }
        if (music) {
            val fresh = !confirmed && sinceSwitch < 25_000   // erster Titel nach dem Umschalten
            if (isPlaylist && !primary.any { it.matches(norm) }) {
                // Kein Playlist-Lied: fängt woanders gerade eins aus der Playlist an? Dann dorthin.
                if (autoSwitch { ranked(limit = 1, onlyPrimary = true).firstOrNull() }) return
                if (g != gen || stationId != currentStationId) return
            }
            if (fitsTitle(norm, stationId) && norm !in played) {
                // Neues passendes Lied auf demselben Sender: einfach weiterhören
                switchedTitle = norm; confirmed = true; waitingForNext = false
                if (!fresh) songStartedAt = now
                currentSongKey = norm
                addPlayed(norm)
                prefs(context).edit().putString("now", Text.clean(title)).apply()
                return
            }
            switchNow(why = "anderer Titel als erwartet")
            return
        }
        // Keine Musik mehr laut Titel (Moderation, Jingle, Werbung): weiter.
        // Kurz nach dem Umschalten nicht – da kommt oft erst der Sendername oder Vorab-Werbung.
        // Viele Sender schicken mitten im Lied ihren Slogan oder "Jetzt auf Radio X" als Titel: hört die
        // Klang-Erkennung noch Musik, ist das Lied nicht vorbei (die Ansage-Erkennung übernimmt, wenn Sprache kommt).
        if (stillMusic()) return
        // Das Lied läuft laut Länge noch lange (Gesang wurde als Sprache gehört): nicht mitten hinein schneiden
        if (NowSong.stationId == currentStationId && NowSong.known() && NowSong.durMs - NowSong.elapsed() > 30_000L && !SoundSense.mostlyTalk(12_000)) return
        if (confirmed || sinceSwitch > 25_000) switchNow(why = "Titel ist kein Lied mehr")
    }

    private val autoSwitches = ArrayDeque<Long>()

    /** Höchstens 3 automatische Sprünge pro Minute, und nie in den ersten 20 s nach einem Sprung (außer der Sender ist kaputt). */
    private fun mayAutoSwitch(force: Boolean = false): Boolean {
        val t = System.currentTimeMillis()
        while (autoSwitches.isNotEmpty() && t - autoSwitches.first() > 60_000L) autoSwitches.removeFirst()
        if (force) return autoSwitches.size < 6
        return autoSwitches.size < 3 && t - switchedAt > 20_000L
    }

    /** Läuft gerade eine automatische Suche? Dann keine zweite gleichzeitig (sonst zwei Sprünge auf einmal). */
    private var switching = false

    /**
     * Automatisch umschalten, mit Sprungbremse. Gezählt wird nur ein echter Sprung
     * (vorher zählte jeder vergebliche Versuch und blockierte dann den nächsten echten Hit).
     * Gibt true zurück, wenn umgeschaltet wurde.
     */
    private suspend fun autoSwitch(force: Boolean = false, pick: () -> Choice?): Boolean {
        if (switching || !mayAutoSwitch(force)) return false
        val g = gen
        val at = switchedAt
        switching = true
        var next = try { withContext(Dispatchers.Default) { pick() } } catch (e: Throwable) { switching = false; throw e }
        // Noch nicht vorgehört? Dann jetzt kurz stumm hineinhören (3 s) und erst dann umschalten: auf dem alten Sender bleiben
        // (spielt dort Musik, läuft sie weiter, sonst ist es stumm), angezeigt wird nur der Sender, der wirklich passt.
        try {
            var tries = 0
            while (tries < 2 && !Cast.active && g == gen && at == switchedAt) {
                val cur = next ?: break
                val id = cur.now.station.id
                if (System.currentTimeMillis() - (probed[id] ?: 0L) < 90_000L) break
                val url = cur.now.station.url
                val st = withTimeoutOrNull(9_000) { SoundProbe(context).listen(url) { Radar.reportSeen(id, it) } } ?: SoundSense.State.UNKNOWN
                probed[id] = System.currentTimeMillis(); if (probed.size > 100) probed.clear()
                if (st != SoundSense.State.TALK) break
                adBad[id] = System.currentTimeMillis(); ban(id); addAdScore(id)
                logSwitch("Vorhören vor Wechsel: Sprache auf ${cur.now.station.name}")
                tries++
                next = withContext(Dispatchers.Default) { choose() ?: choose(allowRepeats = true) }
            }
        } finally { switching = false }
        // Beginnt auf dem alten Sender währenddessen ein Lied und läuft hörbar: dableiben und es ganz spielen (nie anspielen und wegschalten)
        if (next != null && !force && !muted() && SoundSense.active && SoundSense.musicFor(3_000) && !SoundSense.quietWithin(2_500)) return false
        // Inzwischen gestoppt, pausiert, ein anderer Mix oder von Hand umgeschaltet: nichts tun (Stopp bleibt Stopp)
        if (next == null || g != gen || at != switchedAt || job?.isActive != true || player()?.let { it.playWhenReady && it.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE } != true) return false
        autoSwitches.addLast(System.currentTimeMillis())
        waitingForNext = false
        val ps = next.now.station
        logNote("Gewählt: ${ps.name}" + (ps.country.ifBlank { null }?.let { ", $it" } ?: "") + (ps.tags.split(",").take(2).filter { it.isNotBlank() }.joinToString().ifBlank { null }?.let { ", $it" } ?: "") +
            ": \"${next.now.title}\" ${LiveIndex.minRunning(next.now).let { m -> if (LiveIndex.sinceKnown(next.now)) "läuft dort seit ${m / 1000} s" else "läuft dort mindestens seit ${m / 1000} s (Anfang unbekannt)" }}")
        switchTo(commit(next))
        return true
    }

    private var lastSwitchCall = 0L
    private var lastWaitSearch = 0L
    private suspend fun switchNow(force: Boolean = false, why: String = "") {
        if (switching) return
        // Doppelter Aufruf in derselben Sekunde (zwei Titel-Meldungen hintereinander): nur einmal wechseln
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastSwitchCall < 2_000L) return
        lastSwitchCall = nowMs
        logSwitch(why.ifBlank { "weiter" })
        val g = gen
        val at = switchedAt
        // Lieber andere Musik als Moderation: notfalls auch ein schon gespieltes oder irgendein Lied (nicht bei Themen-Mixen)
        val done = autoSwitch(force) {
            takeCandidate() ?: choose() ?: choose(allowRepeats = true) ?: choose(allowRepeats = true, anyMusic = true) ?: ranked(true, true, 1, relaxed = true).firstOrNull()
        }
        // Inzwischen von Hand umgeschaltet: der neue Sender gilt, nicht weiter "warten"
        if (!done && g == gen && at == switchedAt) {
            // Sitzt der Mix seit 15 s auf einem gesperrten Sender (Sprache/Werbung) und nichts Passendes läuft: lieber auf einen Sender
            // der Richtung (z. B. Weihnachtssender) wechseln als stumm auf der Moderation zu hängen
            val cur = currentStationId
            // Themen-Mix (Weihnachten/Kinder): läuft dort ein Lied ohne Thema, auch nach 20 s auf einen Sender der Richtung, nicht ewig dabeibleiben
            val offTheme = themeOnly && System.currentTimeMillis() - switchedAt > 20_000L &&
                LiveIndex.get(cur ?: "")?.title?.let { LiveIndex.isMusic(it) && themeWords?.containsMatchIn(it) != true } == true
            if (cur != null && genreIds.isNotEmpty() && (offTheme || talkBan[cur]?.let { System.currentTimeMillis() - it > 15_000L } == true)) {
                val alt = genreFallback(stations.filter { it.id in genreIds && it.id != cur }.shuffled())
                if (alt != null) { switchedAt = System.currentTimeMillis(); confirmed = false; switchTo(alt); return }
            }
            waitingForNext = true
        }
    }

    private val oddTitleAt = HashMap<String, Long>()

    /** Diagnose-Protokoll: bleibt mehrere Tage (bis 1500 Zeilen, Tageszeile bei Datumswechsel), nicht nur die letzten 150. */
    private fun addLog(line: String) {
        val p = prefs(context)
        val day = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY).format(java.util.Date())
        val head = if (p.getString("switchday", "") != day) {
            p.edit().putString("switchday", day).apply()
            listOf(java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date()) + " | NOTIZ | Tag $day")
        } else emptyList()
        val old = p.getString("switchlog", "")!!.split("\n").filter { it.isNotBlank() }
        p.edit().putString("switchlog", (listOf(line) + head + old).take(1500).joinToString("\n")).apply()
    }

    /** Einzelne Notiz im Protokoll (z. B. Senderwahl, Sperre). */
    fun logNote(text: String) {
        try {
            val line = java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date()) + " | NOTIZ | " + text
            addLog(line)
            TestLog.add(context, "WECHSEL $line")
        } catch (_: Exception) {}
    }

    /** Protokoll der letzten Wechsel (nur Text, kein Ton): wann, warum, was lief. Mehr → Wechsel-Protokoll. */
    private fun logSwitch(why: String) {
        try {
            val st = currentStationId?.let { id -> LiveIndex.get(id)?.station?.name } ?: "?"
            val title = NowSong.title ?: "kein Titel"
            val el = NowSong.elapsed() / 1000
            val line = java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date()) +
                " | $why | $st: $title | ${if (NowSong.known()) "$el s von ${NowSong.durMs / 1000} s" else "$el s"} | Ton ${SoundSense.state} | stumm ${if (muted()) "ja" else "nein"} | ${if (Net.isUnmetered(context)) "WLAN" else "mobil"} | Titel ${if (NowSong.localAt > 0) "vom Sender" else "geschätzt"} | ${if (switchedAt > 0) (System.currentTimeMillis() - switchedAt) / 1000 else 0} s auf dem Sender"
            addLog(line)
            TestLog.add(context, "WECHSEL $line")
            if (TestLog.on(context)) TestLog.reason(why)
        } catch (_: Exception) {}
    }

    /** Wie oft kam auf diesem Sender zuletzt Werbung/Sprache im Mix? (bleibt 7 Tage, bis 10 gezählt) */
    private fun adScore(id: String): Int {
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong("adt_$id", 0L) > 7 * 24 * 3_600_000L) return 0
        return p.getInt("adc_$id", 0)
    }
    /** Zeitfenster der Stunde (5-Min.-Stücke): Nachrichten/Werbung kommen je Sender oft zur gleichen Minute. */
    private fun bucket(t: Long = System.currentTimeMillis()): Int = ((t / 60_000L) % 60 / 5).toInt()
    private fun adBucketScore(id: String): Int {
        val p = prefs(context)
        val b = bucket()
        // dieses und das nächste Fenster (kurz vorher schon meiden)
        return p.getInt("adb_${id}_$b", 0).coerceAtMost(4) + p.getInt("adb_${id}_${(b + 1) % 12}", 0).coerceAtMost(4) / 2
    }
    private fun addAdScore(id: String?) {
        id ?: return
        val k = "adb_${id}_${bucket()}"
        prefs(context).edit().putInt(k, (prefs(context).getInt(k, 0) + 1).coerceAtMost(6)).apply()
        val p = prefs(context)
        p.edit().putInt("adc_$id", (adScore(id) + 1).coerceAtMost(10)).putLong("adt_$id", System.currentTimeMillis()).apply()
    }

    @Volatile private var mutedSince = 0L
    @Volatile private var longMutedSince = 0L
    private var mutedAcc = 0L
    private var adSwitchedFor: String? = null
    private var adBadNow = false
    private var lastAccT = 0L
    private var accFor = -1L
    private val muteJumps = ArrayDeque<Long>()
    /** Sender, die beim Umschalten gleich Werbung/Ansage brachten (Zeitpunkt): 2 Minuten lang (oder bis ein neues Lied kommt) nur im Notfall wählen. */
    /** Sender, auf denen Sprache/Werbung erkannt wurde: 20 Minuten gar nicht mehr als Ziel (auch nicht als Notlösung). */
    private val talkBan = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun tw(ms: Long) = Settings.talkMs(context, ms)
    private fun banMin(id: String) = if (Favorites.isFav(context, "st:$id")) minOf(2, Settings.ruleBan(context)) else Settings.ruleBan(context)
    private fun ban(id: String?) { id ?: return; if (banned(id)) return; logNote("Sender ${LiveIndex.get(id)?.station?.name ?: id} für ${banMin(id)} Min gesperrt (Sprache/Werbung)"); talkBan[id] = System.currentTimeMillis(); if (talkBan.size > 300) talkBan.clear() }
    private fun banned(id: String): Boolean = talkBan[id]?.let { System.currentTimeMillis() - it < banMin(id) * 60_000L } == true
    private val adBad = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun adBad(id: String): Boolean {
        val m = adBad[id] ?: return false
        // Nur kurz (Werbung dauert höchstens ~1 Min.) und sofort vorbei, sobald der Sender nach der Markierung ein neues Lied meldet
        val back = LiveIndex.get(id)?.let { LiveIndex.isMusic(it.title) && it.since > m } == true
        if (back || System.currentTimeMillis() - m > 2 * 60_000L) { adBad.remove(id); return false }
        return true
    }

    private var lastSampleAt = 0L
    private var lastTapStation: String? = null

    private suspend fun loop(myGen: Int) {
        var tick = 0
        while (currentCoroutineContext().isActive && gen == myGen) {
            delay(if (muted()) 1_000L else 3_000L)   // stumm: schneller reagieren, damit die Stille kurz bleibt
            if (gen != myGen) return
            tick++
            val p = player() ?: continue
            // Testmodus: alle ~6 s eine Zeile (Sender, Titel, Ton-Status, stumm) – nur Text
            if (TestLog.on(context) && System.currentTimeMillis() - lastSampleAt >= (if (TestLog.running) 2_000L else 6_000L)) {
                lastSampleAt = System.currentTimeMillis()
                if (TestLog.running && currentStationId != null && currentStationId != lastTapStation) {
                    lastTapStation = currentStationId
                    TestLog.code(context)?.let { cd -> Radar.tapTest(cd, currentStationId!!) }
                }
                val st = currentStationId?.let { id -> LiveIndex.get(id)?.station?.name } ?: "?"
                TestLog.add(context, "${TestLog.stamp()} | $st | ${NowSong.title ?: "-"} | ${if (NowSong.known()) "${NowSong.elapsed() / 1000}/${NowSong.durMs / 1000}s" else "${NowSong.elapsed() / 1000}s"} | Ton ${SoundSense.state} | stumm ${if (muted()) "ja" else "nein"} | ${if (p.isPlaying) "spielt" else "pausiert"} (bereit=${p.playWhenReady} Zustand=${p.playbackState} Unterdr.=${p.playbackSuppressionReason} Lautst.=${"%.1f".format(p.volume)})")
                if (TestLog.on(context)) TestLog.joinSample(context, muted(), SoundSense.state == SoundSense.State.TALK, if (TestLog.running) 2 else 6)
                if (TestLog.on(context)) TestLog.sample(muted(), SoundSense.state == SoundSense.State.TALK, !p.isPlaying, if (TestLog.running) 2 else 6)
                NowSong.title?.let { tt -> if (TestLog.running && (MixLogic.isStationTag(tt) || Ads.isAd(tt))) TestLog.add(context, "PRÜFUNG Anzeige FALSCH: Sender-Text/Werbung als Titel gezeigt: $tt") }
            }
            // Werbung/Ansage steht schon im Titel des Streams (z. B. "kaufland.de - Ein bisschen…"): nicht stumm abwarten, sofort weiter
            run {
                val t = NowSong.title
                if (t != null && NowSong.stationId == currentStationId && System.currentTimeMillis() - switchedAt > 2_500L && t != adSwitchedFor &&
                    (Ads.isAd(t) || !LiveIndex.isMusic(t))) {
                    adSwitchedFor = t
                    addAdScore(currentStationId)
                    adBadNow = true
                }
            }
            if (adBadNow) { adBadNow = false; currentStationId?.let { adBad[it] = System.currentTimeMillis(); ban(it) }; switchNow(force = true, why = "Werbung/Ansage im Titel"); continue }
            // Gestoppt (Stopp gedrückt, Liste leer): Mix beenden – nicht von selbst wieder anfangen
            if (switchedAt > 0 && (p.mediaItemCount == 0 || (p.playbackState == Player.STATE_IDLE && p.playerError == null))) { stop(); return }
            // Pausiert oder kurz unterbrochen (Anruf, Sprachaufnahme, Navi: Audiofokus weg): nichts umschalten und nichts starten
            if (!p.playWhenReady || p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) continue
            // Kaputter Sender: weiter. Ohne Netz (Funkloch) nicht – der Player verbindet von selbst neu, sobald Netz da ist
            val broken = p.playerError != null && Net.online(context)
            // Länge bekannt und überschritten, Titel aber unverändert: Lied ist vorbei (Moderator redet o. Ä.)
            // Klang-Erkennung hört noch Musik: Lied ist länger als gedacht (andere Fassung, Anfang vom Server ungenau)
            // oder der Sender hat das nächste Lied ohne neuen Titel angefangen. Mitten in Musik nie abwürgen
            // (früher nach 1 Min. – das schnitt das nächste Lied an); umgeschaltet wird bei Pause, Moderation oder Werbung.
            val overrun = NowSong.stationId == currentStationId && NowSong.overrun() &&
                NowSong.title?.let { sameSong(Scanner.normalize(it), switchedTitle) } == true &&
                (!musicGoesOn() || (SoundSense.quietWithin(3_500) && !stationFits()))
            if ((broken || overrun) && (!waitingForNext || tick % 3 == 0)) { switchNow(force = broken, why = if (broken) "Sender kaputt" else "Lied laut Länge vorbei"); continue }
            // Klang-Erkennung hört Moderation/Werbung zwischen den Liedern (ist schon stumm): gleich zum nächsten Hit
            if ((!waitingForNext || tick % 5 == 0) && muteForTalk() && (SoundSense.talkFor(tw(3_000)) || SoundSense.mostlyTalk(tw(6_000)))) {
                // Frisch umgeschaltet und dort nur Sprache: nicht die üblichen 20 s abwarten, sondern gleich weiter
                addAdScore(currentStationId); ban(currentStationId); switchNow(force = SoundSense.talkFor(tw(6_000)) && System.currentTimeMillis() - switchedAt > Settings.ruleGrace(context) * 1_000L, why = "Sprache gehört"); continue
            }
            // Stumm wegen Werbung/Ansage (auch bekannte Vorab-Werbung): nicht abwarten, nach ~6 s zu einem anderen bekannten Lied
            // Nur, wenn der Sender wirklich spielt (nicht beim Verbinden/Puffern: sonst Endlosschleife) und nicht gleich nach einem Sprung
            if (muted() && p.isPlaying && p.playbackState == Player.STATE_READY && System.currentTimeMillis() - switchedAt > 10_000L) {
                if (mutedSince == 0L) mutedSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - mutedSince > 5_500L) {
                    // Gleich nach dem Umschalten stumm = dieser Sender hat Werbung/Ansage am Anfang: einige Stunden nicht mehr als Ziel
                    val sid = currentStationId
                    if (sid != null && System.currentTimeMillis() - switchedAt < 45_000L) { adBad[sid] = System.currentTimeMillis(); if (adBad.size > 200) adBad.clear() }
                    addAdScore(sid); ban(sid)
                    mutedSince = 0L
                    // Sicherung gegen Schleifen: höchstens 3 solche Sprünge in 2 Minuten
                    val nowT = System.currentTimeMillis()
                    while (muteJumps.isNotEmpty() && nowT - muteJumps.first() > 120_000L) muteJumps.removeFirst()
                    if (muteJumps.size < 3) { muteJumps.addLast(nowT); switchNow(force = true, why = "stumm seit 5 s") }
                    continue
                }
            } else mutedSince = 0L
            // Sicherung: nie minutenlang stumm hängen bleiben (Sprünge oben sind begrenzt, Sprecher-Sender ohne Titel o. Ä.).
            // Länger als 15 s am Stück stumm = zu einem anderen Sender, auch wenn die Sprung-Grenze oben schon erreicht ist.
            if (muted() && p.isPlaying) {
                if (longMutedSince == 0L) longMutedSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - longMutedSince > 15_000L) { longMutedSince = 0L; switchNow(force = true, why = "stumm seit 15 s"); continue }
            } else longMutedSince = 0L
            // Wechselt der Ton auf einem Sender ständig zwischen laut und stumm (Moderation/Werbung mit Musik dazwischen),
            // setzen die Zähler oben jedes Mal zurück: darum die stumme Zeit je Sender zusammenzählen (Betreiber: ~1 Min. auf rs2 hängen).
            val accT = System.currentTimeMillis()
            if (accFor != switchedAt) { accFor = switchedAt; mutedAcc = 0L; lastAccT = accT }
            if (muted() && p.isPlaying) mutedAcc += (accT - lastAccT).coerceIn(0L, 4_000L)
            lastAccT = accT
            if (mutedAcc >= 12_000L && accT - switchedAt > Settings.ruleGrace(context) * 1_000L) {
                mutedAcc = 0L; addAdScore(currentStationId); ban(currentStationId)
                switchNow(force = true, why = "insgesamt 12 s stumm auf dem Sender"); continue
            }
            // Vorhören kurz vor Liedende (ca. 25 s): den nächsten Sender stumm anhören, damit beim Wechsel schon feststeht, ob
            // dort Musik läuft (kostet ~100 KB je Lied, auch mobil). Beim Überspringen gilt sonst nur das 20-s-Vorhören im WLAN.
            run {
                if (NowSong.stationId == currentStationId && NowSong.known()) {
                    val left = NowSong.durMs - NowSong.elapsed()
                    val key = NowSong.title
                    if (left in 8_000L..28_000L && key != null && key != endProbeFor && !probing && !stationFits()) {
                        endProbeFor = key
                        scope.launch {
                            val next = withContext(Dispatchers.Default) { choose() }
                            if (gen == myGen && next != null) { candidate = System.currentTimeMillis() to next; verifyCandidate(myGen, force = true) }
                        }
                    }
                }
            }
            // Liedende sekundengenau bekannt: kurz vor Schluss umschalten, bevor die Moderation anfängt
            planEndSwitch(myGen)
            // Wartet auf einen Hit und spielt dabei gerade ein Lied (Ersatzsender): das Lied zu Ende laufen lassen, nie mitten
            // hinein schneiden (Betreiber). Gewechselt wird erst kurz vor Schluss, bei Pause, Moderation oder Werbung.
            val songLeft = if (NowSong.stationId == currentStationId && NowSong.known()) NowSong.durMs - NowSong.elapsed() else -1L
            // Sprache hat immer Vorrang: nur halten, wenn die Klang-Erkennung keine Sprache hört
            // Lied läuft laut Server/Titel noch lange: Gesang wird oft als "Sprache" erkannt, dann nur bei lang anhaltender Sprache schneiden
            val songMid = songLeft > 30_000L && NowSong.title?.let { LiveIndex.isMusic(it) } == true
            val talkHeard = SoundSense.active && (if (songMid) SoundSense.mostlyTalk(12_000) else (SoundSense.talkFor(2_000) || SoundSense.mostlyTalk(6_000)))
            val holdSong = !muted() && !talkHeard && (musicGoesOn() || (songLeft > 12_000L && NowSong.title?.let { LiveIndex.isMusic(it) } == true)) &&
                !SoundSense.quietWithin(2_500) && (System.currentTimeMillis() - switchedAt < 8 * 60_000L || songLeft > 25_000L || stationFits())
            // Höchstens alle 45 s neu suchen (sonst Dauer-Vorhören: Daten und Akku, und viele Sender wegen Vorhören-Sprache gesperrt)
            if (waitingForNext && tick % 3 == 0 && !holdSong && System.currentTimeMillis() - lastWaitSearch > (if (currentStationId?.let { talkBan.containsKey(it) } == true) 10_000L else 45_000L)) { lastWaitSearch = System.currentTimeMillis(); switchNow(why = "wartet auf nächsten Hit"); continue }
            if (tick % 7 != 0) continue   // ca. alle 20 Sekunden: Server-Stand + nächsten Kandidaten vorbereiten
            poll(force = false)
            if (gen != myGen) return
            // Liedlängen der frisch angefangenen Lieder holen (damit fast vorbei nicht gewählt wird)
            withContext(Dispatchers.Default) {
                LiveIndex.fresh().filter { LiveIndex.isMusic(it.title) && System.currentTimeMillis() - it.since < 150_000 && !Covers.known(it.title) }
                    .sortedByDescending { it.since }.take(12)
            }.forEach { n -> scope.launch { Covers.load(n.title) } }
            val prepared = withContext(Dispatchers.Default) { choose() }
            if (gen != myGen) return
            candidate = prepared?.let { System.currentTimeMillis() to it }
            verifyCandidate(myGen)
            refreshQueue()
            // Ohne Titel im Stream (z. B. beim Casten oder Sender ohne Titel): Server-Stand entscheidet
            val local = !Cast.active && System.currentTimeMillis() - lastLocal < 10 * 60_000L
            if (local) continue
            val now = currentStationId?.let { LiveIndex.get(it) } ?: continue
            val stillHit = (switchedTitle == null || sameSong(now.normalized, switchedTitle)) && LiveIndex.isMusic(now.title)
            val tooLong = NowSong.durMs == 0L && System.currentTimeMillis() - songStartedAt > 9 * 60_000L
            // Server-Stand ist bis zu ~1,5 Min. alt: hört die Klang-Erkennung noch Musik, nicht umschalten
            if ((!stillHit || tooLong) && !musicGoesOn()) {
                if (LiveIndex.isMusic(now.title) && fitsTitle(now.normalized, now.station.id) && now.normalized !in played) {
                    switchedTitle = now.normalized; songStartedAt = startOf(now)
                    addPlayed(now.normalized)
                } else switchNow(why = "Server: Lied vorbei")
            }
        }
    }

    private var endTimer: Job? = null

    @Volatile private var probing = false
    private var endProbeFor: String? = null
    @Volatile private var lastProbeAt = 0L
    private val probed = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Vorhören: den nächsten Sender kurz stumm anhören. Läuft dort Sprache/Werbung, wird er verworfen und ein anderer
     * gewählt, bevor der Mix umschaltet. Nur im WLAN, nichts wird gespeichert.
     */
    private fun verifyCandidate(myGen: Int, force: Boolean = false) {
        val c = candidate?.second ?: return
        val id = c.now.station.id
        val unmetered = Net.isUnmetered(context)
        // WLAN: alle ~20 s, damit "Weiter" von Hand gleich einen sauberen Sender hat. Mobil: höchstens 1x pro Minute (~60 KB), spart Daten.
        if (probing || Cast.active || (!force && !unmetered && System.currentTimeMillis() - lastProbeAt < 60_000L)) return
        if (System.currentTimeMillis() - (probed[id] ?: 0L) < 90_000L) return
        probing = true
        lastProbeAt = System.currentTimeMillis()
        scope.launch {
            try {
                val st = SoundProbe(context).listen(c.now.station.url) { Radar.reportSeen(id, it) }
                probed[id] = System.currentTimeMillis(); if (probed.size > 100) probed.clear()
                if (gen != myGen) return@launch
                if (st == SoundSense.State.TALK) {
                    adBad[id] = System.currentTimeMillis(); if (adBad.size > 200) adBad.clear()
                    ban(id); addAdScore(id)
                    logSwitch("Vorhören: Sprache auf ${c.now.station.name}")
                    val next = withContext(Dispatchers.Default) { choose() }
                    if (gen == myGen && candidate?.second === c) candidate = next?.let { System.currentTimeMillis() to it }
                }
            } finally { probing = false }
        }
    }

    /** Läuft ein Lied mit sekundengenau bekanntem Anfang und bekannter Länge, kurz vor dem Ende umschalten. */
    private fun planEndSwitch(myGen: Int) {
        if (endTimer?.isActive == true) return
        // Auch mit Anfang vom Server (auf wenige Sekunden genau): kurz vor Schluss vorbereiten, dann umschalten,
        // sobald die Musik aufhört (die Klang-Erkennung wartet, solange noch Musik läuft)
        if (NowSong.stationId != currentStationId || !NowSong.known()) return
        // Gelernter Versatz dieses Senders (Server liegt oft um Sekunden daneben): Ende früher/später erwarten
        val sid = currentStationId
        val off = if (NowSong.startLocal || sid == null) 0L else endOffset(sid)
        val left = NowSong.durMs + off - NowSong.elapsed()
        if (left !in 0L..9_000L) return
        val title = NowSong.title
        endTimer = scope.launch {
            // Vorladen, nur kurz vor dem Wechsel: nächsten Sender jetzt aussuchen und die Verbindung aufbauen
            // (Name auflösen, Verschlüsselung, ein paar KB). Beim Umschalten ist der Sender dann schneller da.
            val next = withContext(Dispatchers.Default) { choose() }
            if (gen != myGen) return@launch
            val keep = candidate?.takeIf { System.currentTimeMillis() - it.first < 40_000L && probed.containsKey(it.second.now.station.id) && it.second.now.station.id != currentStationId }
            if (keep != null) warmUp(keep.second.now.station.url)
            else if (next != null) { candidate = System.currentTimeMillis() to next; warmUp(next.now.station.url) }
            // Anfang nur vom Server (± ein paar Sekunden): lieber etwas später, damit das Lied nicht abgeschnitten wird
            delay((left - if (NowSong.startLocal) 300L else -3_000L).coerceAtLeast(0L))
            // Liedlänge stimmt nicht immer (Radio-Fassung, Titel kam früher, Anfang vom Server ± 20 s): solange noch
            // Musik zu hören ist, warten und erst umschalten, wenn sie aufhört. Läuft die Musik weiter, hat der Sender
            // oft schon das nächste Lied angefangen: dann nicht mitten hinein schneiden (früher nach 20 s),
            // sondern bei der nächsten Pause/Moderation wechseln (macht die Schleife über "overrun").
            var waited = 0L
            // Kurze Pause am Pegel gehört: das war der Liedwechsel. Passt der Sender zum Mix (Weihnachts-/Genre-Sender,
            // Lieblingssender), einfach dranbleiben, wenn gleich das nächste Lied kommt – gewechselt wird erst bei
            // Moderation/Werbung. Sonst genau an der Pause umschalten.
            val fits = stationFits()
            // Ausblenden am Liedende ist auch leise: nur dann als Pause werten, wenn das Lied laut Länge (fast) vorbei ist
            fun quietNow(ms: Long) = SoundSense.quietWithin(ms) && NowSong.elapsed() >= NowSong.durMs - 1_000L
            var learned = false
            while (musicGoesOn() && (fits || !quietNow(1_500)) && waited < 25_000L && gen == myGen && NowSong.title == title) {
                delay(500); waited += 500
                // Pause am Pegel kurz vor/nach dem erwarteten Ende = echtes Liedende: Abweichung für diesen Sender merken
                if (!learned && !NowSong.startLocal && sid != null && SoundSense.quietWithin(1_000) && NowSong.elapsed() in NowSong.durMs - 25_000L..NowSong.durMs + 40_000L)
                    { learned = true; learnEnd(sid, NowSong.elapsed() - NowSong.durMs) }
            }
            if (musicGoesOn() && (fits || !quietNow(2_000))) return@launch
            if (gen == myGen && NowSong.title == title && NowSong.stationId == currentStationId && player()?.playWhenReady == true) switchNow(why = "Liedende (geplant)")
        }
    }

    private val endPrefs by lazy { context.applicationContext.getSharedPreferences("hitmix_endoff", Context.MODE_PRIVATE) }
    private fun endOffset(stationId: String): Long = endPrefs.getLong(stationId, 0L)
    /** Abweichung (ms) des echten Liedendes von der Server-Rechnung: je Sender gemittelt, höchstens ±20 s. */
    private fun learnEnd(stationId: String, errMs: Long) {
        val old = endPrefs.getLong(stationId, 0L)
        logNote("Liedende gelernt: ${LiveIndex.get(stationId)?.station?.name ?: stationId}: echtes Ende ${errMs / 1000} s gegen Server-Rechnung (vorher gemerkt ${old / 1000} s)")
        val n = endPrefs.getInt("n_$stationId", 0)
        endPrefs.edit().putLong(stationId, MixLogic.nextEndOffset(old, n, errMs)).putInt("n_$stationId", (n + 1).coerceAtMost(50)).apply()
    }

    /** Verbindung zum nächsten Sender schon mal aufbauen und gleich wieder schließen (höchstens 8 KB). */
    private fun warmUp(url: String) {
        if (Cast.active || url.isBlank()) return
        scope.launch(Dispatchers.IO) {
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 4_000; c.readTimeout = 4_000
                c.setRequestProperty("User-Agent", "Hitradar/1.0")
                try { c.inputStream.use { it.read(ByteArray(8 * 1024)) } } finally { c.disconnect() }
            } catch (_: Exception) {}
        }
    }

    // ---------- Wie schnell ein Sender nach dem Umschalten spielt (auf dem Handy gemerkt) ----------
    private val speedPrefs by lazy { context.applicationContext.getSharedPreferences("hitmix_speed", Context.MODE_PRIVATE) }

    private fun startDelay(stationId: String): Long = speedPrefs.getLong(stationId, 0L)

    private fun rememberStart(stationId: String, ms: Long) {
        val old = speedPrefs.getLong(stationId, 0L)
        val v = if (old == 0L) ms else (old * 2 + ms) / 3
        speedPrefs.edit().putLong(stationId, v.coerceIn(1L, 30_000L)).apply()
    }

    /** Hört die Klang-Erkennung gerade sicher Musik? (nur wenn sie läuft) */
    private fun stillMusic() = SoundSense.active && SoundSense.musicFor(3_000)

    /** Läuft hörbar weiter Musik (auch über kurze Wackler bei Gesang/leisen Stellen hinweg)? Dann ist kein Liedende. */
    private fun musicGoesOn() = SoundSense.active && (SoundSense.musicFor(3_000) || SoundSense.mostlyMusic(8_000))

    /** Dasselbe Lied, nur anders geschrieben ("(Radio Edit)", feat., Reihenfolge)? Dann kein neues Lied. */
    private fun sameSong(a: String, b: String?): Boolean = MixLogic.sameSong(a, b)

    /** Liedanfang: genau, wenn bekannt – sonst "läuft mindestens seit" (nicht 30 Min. zurück, sonst gilt jedes Lied sofort als zu lang). */
    private fun startOf(n: LiveIndex.Now): Long {
        val t = System.currentTimeMillis()
        return if (LiveIndex.sinceKnown(n, t)) n.since else t - LiveIndex.minRunning(n, t)
    }

    /** Lied ist fast vorbei (weniger als 1,5 Min. übrig, Länge unbekannt: älter als 2 Min.): gar nicht erst hinschalten. */
    private fun almostOver(n: LiveIndex.Now, t: Long): Boolean {
        // Anfang unbekannt: wir wissen nur, seit wann wir das Lied dort sehen (ein Lied, das wir schon 4 Min. sehen, ist fast vorbei)
        if (!LiveIndex.sinceKnown(n, t)) {
            val seenFor = t - (n.since + LiveIndex.UNKNOWN_AGE)
            return MixLogic.unknownStartAlmostOver(seenFor, Covers.byKey(n.normalized)?.durMs ?: 0L)
        }
        val dur = Covers.byKey(n.normalized)?.durMs ?: 0L
        val acc = Radar.serverAcc(n.station.id).let { if (it >= 0) it * 1000L else 10_000L }
        return MixLogic.almostOver(t - n.since, dur, acc)
    }

    /**
     * Soll wegen Sprache stumm sein? Klang-Erkennung hört seit 1,5 s nur Sprache, und es läuft gerade kein Lied
     * (oder das Lied ist laut Länge vorbei). Mitten in einem Lied (Rap, gesprochene Stelle, Intro) nie.
     */
    fun muteForTalk(): Boolean {
        if (!Settings.skipTalk(context)) return false
        // Es gibt gerade keinen anderen passenden Hit zum Wechseln und der Sender zeigt ein echtes Lied: nicht stumm bleiben
        // (Chor/Gesang wird oft als Sprache erkannt: sonst läuft das Lied minutenlang ohne Ton)
        if (waitingForNext && NowSong.stationId == currentStationId && NowSong.title?.let { MixLogic.isMusicTitle(it) && !Ads.isAd(it) } == true) { talkSince = 0L; return false }
        val r = talkNow()
        val t = System.currentTimeMillis()
        if (r) talkHoldUntil = t + 3_000L
        // Kein Flackern Stumm/Laut: nach Sprache mindestens 3 s stumm bleiben, auch wenn die Erkennung kurz "Musik" meldet
        if (!r) { if (talkSince != 0L && t < talkHoldUntil) return true; if (talkSince != 0L) logSwitch("Stumm vorbei: wieder laut nach ${(t - talkSince) / 1000} s"); talkSince = 0L; return false }
        if (talkSince == 0L) {
            talkSince = t
            logSwitch("Stumm geschaltet: " + when {
                NowSong.title == null -> "Sprache gehört, Sender nennt keinen Titel"
                NowSong.known() && NowSong.elapsed() > NowSong.durMs - 15_000L -> "Lied fast zu Ende, Sprache gehört"
                else -> "Sprache oder Werbung gehört, Titel noch Lied"
            })
        }
        // Nie endlos stumm (Nachrichten, Talkshow, nichts anderes zu finden): nach 5 Min. wieder hörbar (lieber stumm als Sprache)
        return t - talkSince < 300_000L
    }
    @Volatile private var talkSince = 0L
    @Volatile private var talkHoldUntil = 0L

    /** Kinder-Mix auf einem Kindersender im Heimatland: Geschichten/Märchen sind gewollt, Sprache ist dort keine Werbung. */
    private fun kidsTalkOk(): Boolean {
        if (!kidsMix) return false
        val st = currentStationId?.let { LiveIndex.get(it)?.station } ?: return false
        return MixLogic.kidsStoryStation(st.tags, st.name, st.country, Region.home())
    }

    private val diagNoted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun noteOnce(key: String, text: String) { if (diagNoted.add(key)) { if (diagNoted.size > 200) diagNoted.clear(); logNote(text) } }

    private fun talkNow(): Boolean {
        if (kidsTalkOk()) {
            if (SoundSense.talkFor(3_000)) noteOnce("kids-" + currentStationId + "-" + (switchedAt / 600_000L), "Kinder-Geschichte durchgelassen: Sprache auf ${LiveIndex.get(currentStationId ?: "")?.station?.name ?: "Kindersender"} (Kindersender im Heimatland, kein Stumm/keine Sperre)")
            return false
        }
        if (NowSong.title == null && NowSong.sinceTune() in 1L..20_000L && SoundSense.talkFor(tw(3_000L)) && !SoundSense.talkFor(tw(6_000L)))
            noteOnce("grace-" + currentStationId + "-" + switchedAt, "Schonfrist: Sprache ohne Titel in den ersten 20 s, ich warte noch kurz (${LiveIndex.get(currentStationId ?: "")?.station?.name ?: "Sender"})")
        if (job?.isActive != true || NowSong.stationId != currentStationId) return false
        val talking = SoundSense.talkFor(tw(2_000))
        if (!talking && NowSong.title == null) return false
        // Kein Lied gemeldet: nur, wenn der Sender überhaupt Titel schickt und zuletzt "kein Lied" gemeldet hat
        // (Moderation/Jingle). Sender ohne Titel: Gesang und Sprache sind dort nicht sicher zu trennen, lieber nichts tun.
        if (NowSong.title == null) return NowSong.localAt > 0 ||
            // Gerade umgeschaltet und dort läuft Werbung/Moderation statt des erwarteten Liedes: auch ohne Titel stumm
            (NowSong.sinceTune() in 1L..60_000L && SoundSense.talkFor(tw(MixLogic.talkNeededMs(true, NowSong.sinceTune()))))
        if (talking && NowSong.known() && NowSong.elapsed() > NowSong.durMs - 15_000L) return true
        // Viele Sender lassen den Liedtitel stehen, während schon moderiert oder Werbung gespielt wird.
        // Hört die Klang-Erkennung dann länger überwiegend Sprache, ist das Lied vorbei – auch ohne bekannte Länge.
        // (Mitten in einem Lied mit bekannter Länge länger warten: gesprochene Stellen, Rap-Intro.)
        val heard = System.currentTimeMillis() - NowSong.titleAt
        if (NowSong.titleAt == 0L) return false
        // Moderator über dem Liedanfang (Titel kommt oft früher als die Musik): 5 s reine Sprache am Stück genügen sofort
        // Erst 5,5 s nach dem Titelwechsel: davor stammt die Sprache noch vom Spot/Jingle davor, nicht vom neuen Lied
        if (heard >= 5_500L && SoundSense.talkFor(tw(if (heard < 25_000L && NowSong.title?.let { MixLogic.isMusicTitle(it) && !Ads.isAd(it) } == true) 8_000L else 5_000L))) { if (heard < 25_000L || NowSong.elapsed() < 25_000L || (!NowSong.known() && heard >= 150_000L) || (NowSong.known() && NowSong.elapsed() >= NowSong.durMs - 30_000L)) return true }
        if (heard < 25_000L) return false
        val midKnown = NowSong.known() && NowSong.elapsed() < NowSong.durMs - 30_000L && NowSong.elapsed() > 25_000L
        // Mitten im Lied mit sekundengenau bekanntem Anfang: Sprache heißt Gesang/Chor/Rap, nie Werbung (Werbung kommt am Liedende)
        if (midKnown && NowSong.startAccMs <= 5_000L) return false
        // Länge/Anfang unbekannt, Titel steht erst seit unter 2,5 Min.: das Lied läuft sehr wahrscheinlich noch (leiser Gesang wird oft als Sprache gehört)
        val midUnknown = !NowSong.known() && heard < 150_000L && NowSong.title?.let { MixLogic.isMusicTitle(it) && !Ads.isAd(it) } == true
        return SoundSense.mostlyTalk(tw(if (midKnown || midUnknown) 16_000L else 6_000L))
    }

    /** Vorbereiteten Kandidaten nehmen, wenn er noch stimmt (läuft noch dasselbe Lied, nicht zu alt). */
    private fun takeCandidate(): Choice? {
        val (at, c) = candidate ?: return null
        candidate = null
        if (System.currentTimeMillis() - at > 60_000L) return null
        val cur = LiveIndex.get(c.now.station.id) ?: return null
        if (cur.normalized != c.now.normalized || c.now.station.id == currentStationId) return null
        // Inzwischen wegen Sprache/Werbung gesperrt (z. B. gerade dort gewesen): nicht wieder dorthin zurück
        if (banned(c.now.station.id) || adBad(c.now.station.id)) return null
        if (c.key in played || !isNew(cur, false)) return null
        if (almostOver(cur, System.currentTimeMillis())) return null
        return c
    }

    /** Läuft der Mix gerade auf einem Sender, der als Ganzes passt (Genre-/Themen-Sender, Lieblingssender bei offenen Mixen)? */
    private fun stationFits(): Boolean = currentStationId?.let { id ->
        id in genreIds || (!focused && Favorites.isFav(context, "st:$id"))
    } == true

    /** Passt dieses Lied zum Mix? (Liste, Genre-Sender, Thema oder bekannter Hit bei offenen Mixen) */
    private fun fitsTitle(norm: String, stationId: String): Boolean =
        songs.any { it.matches(norm) } || (!themeOnly && stationId in genreIds) || themeWords?.containsMatchIn(norm) == true ||
            (!strict && !focused && genreIds.isEmpty() && (Radar.chartPlays[norm] ?: 0) >= 15) ||
            // Sender mit Herz (Favorit): dort bleiben, solange Musik ohne Ansage weiterläuft – nur bei offenen Mixen
            // (im Rock-Mix bleibt er nicht auf dem Lieblings-Popsender, außer der ist selbst ein Rocksender, s. genreIds)
            (!focused && Favorites.isFav(context, "st:$stationId"))

    // ---------- Zurück: der vorherige Sender (live, also mit dem Lied, das dort jetzt läuft) ----------
    private var currentStation: Station? = null
    private val history = ArrayDeque<Station>()

    /** Zum vorherigen Sender zurück. Es ist Live-Radio: man hört, was dort jetzt läuft, nicht den alten Liedanfang. */
    fun previous(): Boolean = goBack(null)

    /** Zurück zum vorherigen Sender, oder (aus der Wiedergabeliste angetippt) direkt zu einem bestimmten. */
    private fun goBack(targetId: String?): Boolean {
        if (job?.isActive != true) return false
        if (targetId != null) {
            val i = history.indexOfLast { it.id == targetId }
            if (i < 0) return false
            while (history.size > i + 1) history.removeLast()
        }
        // Den Sender, der gerade läuft, und Sender mit Werbung/Ansage überspringen (sonst landet man immer wieder beim selben)
        var st: Station? = null
        var fallback: Station? = null
        while (st == null) {
            val c = history.removeLastOrNull() ?: break
            if (c.id == currentStationId) continue
            if (Cast.active && !Cast.isHttps(c.url)) continue
            if (fallback == null) fallback = c
            val live = LiveIndex.get(c.id)
            if (targetId != null || live == null || LiveIndex.isMusic(live.title)) st = c
        }
        if (st == null) st = fallback ?: return false
        val now = LiveIndex.get(st.id)
        currentStation = st
        currentStationId = st.id
        currentSongKey = now?.normalized
        switchedTitle = now?.normalized
        songStartedAt = now?.let { startOf(it) } ?: System.currentTimeMillis()
        waitingForNext = false
        candidate = null
        val song = now?.title?.takeIf { LiveIndex.isMusic(it) }
        prefs(context).edit().putString("now", "Zurück zu ${st.name}" + (song?.let { " · läuft jetzt: $it" } ?: " · live"))
            .putBoolean("prev", history.isNotEmpty()).apply()
        switchTo(st.toEntry(song).toMediaItem())
        return true
    }

    private val pastTitles = HashMap<String, String>()
    private fun rememberPast(st: Station) {
        LiveIndex.get(st.id)?.title?.takeIf { LiveIndex.isMusic(it) }?.let { pastTitles[st.id] = it }
        if (pastTitles.size > 60) pastTitles.clear()
    }

    fun hasPrevious() = job?.isActive == true && history.isNotEmpty()

    /** Daumen runter im laufenden Mix: merken und sofort zum nächsten passenden Lied. */
    suspend fun dislike(title: String, wholeArtist: Boolean): Boolean {
        if (wholeArtist) Dislikes.addArtist(context, title) else Dislikes.addSong(context, title)
        candidate = null
        return if (job?.isActive == true) next() else false
    }

    private var rotation = 0

    private suspend fun poll(force: Boolean, maxAge: Long = 0L) {
        val wifi = Net.isUnmetered(context)
        // Server ist weg, die Liste hat aber nur die Genre-Sender (oder gar keine): selbst genug Sender abfragen
        if (!Radar.ok && !favOnly && !widened && stations.size < 60) {
            widened = true
            val base = try { StationRepository.load(context, big = false) } catch (_: Exception) { emptyList() }
            stations = (stations + base).distinctBy { it.id }.take(if (wifi) 400 else 220)
        }
        if (force || wifi) {
            LiveIndex.refresh(stations, maxAgeMs = if (force) maxAge else 15_000L)
            return
        }
        // Mobil: Statusseiten (fast keine Daten) + jedes Mal ein paar Sender direkt, reihum
        LiveIndex.refresh(stations, maxAgeMs = 15_000L, statusOnly = true)
        // Genre-Sender (z. B. Weihnachtssender) häufiger anschauen
        // Ohne Server kostet jede Sender-Abfrage ~16–32 KB: mobil sparsam (vorher bis ~90 MB pro Stunde)
        val genre = stations.filter { it.id in genreIds }.take(12)
        if (genre.isNotEmpty()) LiveIndex.refresh(genre, maxAgeMs = 60_000L)
        val batch = if (Settings.saver(context)) 6 else 12
        if (stations.isNotEmpty()) {
            val from = rotation % stations.size
            val part = (stations.drop(from) + stations.take(from)).take(batch)
            rotation += batch
            LiveIndex.refresh(part, maxAgeMs = 15_000L)
        }
    }

    /** Sucht einen Sender, auf dem gerade ein Hit läuft – am liebsten einen, der eben erst angefangen hat. */
    /**
     * Sucht den nächsten Sender, am liebsten einen, auf dem der Song eben erst angefangen hat:
     * 1. ein Song aus der Hitliste, 2. Musik auf einem Genre-Sender,
     * 3. ein Song von einem Künstler aus der Liste, 4. (nur bei "Weiter") irgendeine Musik.
     */
    class Choice(val now: LiveIndex.Now, val key: String)

    /** Testmodus: wie viele Lieder bleiben nach jeder Filterstufe übrig? */
    private fun diagCounts(): String = runCatching {
        val t = System.currentTimeMillis()
        val f = LiveIndex.fresh()
        val m = f.filter { LiveIndex.isMusic(it.title) }
        val d = m.filter { (it.title.contains(" - ") || it.title.contains(" – ")) }
        val b = d.filter { !banned(it.station.id) }
        val k = b.filter { LiveIndex.sinceKnown(it, t) }
        val o = k.filter { !almostOver(it, t) }
        "Server ${if (Radar.ok) "ok" else "AUS"}, live ${f.size}, Musik ${m.size}, mit ' - ' ${d.size}, nicht gesperrt ${b.size}, Anfang bekannt ${k.size}, nicht fast vorbei ${o.size}, gesperrt ${talkBan.size}, schon gespielt ${played.size}"
    }.getOrDefault("?")

    private fun commit(c: Choice): MediaItem {
        val n = c.now
        if (TestLog.on(context)) TestLog.joinStart(context, n.station.name)
        if (TestLog.on(context)) TestLog.add(context, "WAHL ${TestLog.stamp()} ${n.station.name}: ${n.title} | " + diagCounts())
        if (TestLog.on(context)) {
            val tn = System.currentTimeMillis()
            val dur = Covers.byKey(n.normalized)?.durMs ?: 0L
            val left = if (LiveIndex.sinceKnown(n, tn) && dur > 0) (dur - (tn - n.since)) / 1000 else -1L
            val bad = almostOver(n, tn) || (left in 0..45) || MixLogic.isStationTag(n.title) || Ads.isAd(n.title) || !MixLogic.isMusicTitle(n.title) ||
                (kidsMix && themeWords?.containsMatchIn(n.title) != true) || (themeOnly && !kidsMix && themeWords?.containsMatchIn(n.title) != true && !relaxTheme)
            run {
                val known = ((LiveIndex.popularity()[n.normalized] ?: 1) > 1) || (Radar.chartPlays[n.normalized] ?: 0) > 0
                TestLog.pick(n.station.country, known, Covers.byKey(n.normalized) != null, LiveIndex.sinceKnown(n, tn), bad)
            }
            TestLog.add(context, "PRÜFUNG Wahl ${if (bad) "FALSCH" else "OK"}: ${n.title} | Rest ${if (left >= 0) "$left s" else "unbekannt"} | Anfang ${if (LiveIndex.sinceKnown(n, tn)) "bekannt" else "unbekannt"} | Cover ${if (Covers.byKey(n.normalized) != null) "ja" else "nein"}")
        }
        // Für "Zurück": vorherigen Sender merken
        currentStation?.let { prev -> if (prev.id != n.station.id && history.lastOrNull()?.id != prev.id) { rememberPast(prev); history.addLast(prev); while (history.size > 20) history.removeFirst() } }
        if (history.isNotEmpty()) prefs(context).edit().putBoolean("prev", true).apply()
        currentStation = n.station
        currentStationId = n.station.id
        currentSongKey = c.key
        switchedTitle = n.normalized
        songStartedAt = startOf(n)
        talkSince = 0L
        addPlayed(c.key)
        addPlayedName(n.title)
        if (n.normalized != c.key) addPlayed(n.normalized)
        prefs(context).edit().putString("now", "${n.title} · ${n.station.name}").apply()
        return n.station.toEntry(n.title).toMediaItem()
    }

    private fun choose(allowRepeats: Boolean = false, anyMusic: Boolean = false): Choice? =
        ranked(allowRepeats, anyMusic, 1).firstOrNull()

    /** Die besten Kandidaten der Reihe nach (für "Als Nächstes" in der Wiedergabeliste). */
    private fun ranked(allowRepeats: Boolean = false, anyMusic: Boolean = false, limit: Int = 6, onlyPrimary: Boolean = false,
                       relaxed: Boolean = false, merge: Boolean = false): List<Choice> {
        val t = System.currentTimeMillis()
        // Jedes Mal neu: Server kann während des Mix weg- oder wiederkommen
        onlyListed = favOnly || !Radar.ok
        val ids = if (onlyListed) stations.map { it.id }.toHashSet() else null
        val currentTitle = currentStationId?.let { LiveIndex.get(it) }?.normalized
        val noSongs = Dislikes.songs(context); val noArtists = Dislikes.artists(context)
        val popF = LiveIndex.popularity()
        val dach = Region.home()
        val pool0 = LiveIndex.fresh().filter {
            (ids == null || it.station.id in ids) && it.station.id != currentStationId && it.normalized != currentTitle &&
                LiveIndex.isMusic(it.title) && !banned(it.station.id) &&
                // Weihnachts-Mix: nur Weihnachtslieder, auch in den Notstufen (kein Schlager von einem Weihnachtssender)
                (!themeOnly || relaxTheme || themeWords?.containsMatchIn(it.title) == true) &&
                // Ein Lied heißt "Künstler - Titel": Sendungsnamen wie "Eftermiddag i P4 Stockholm" nie als Lied nehmen
                (it.title.contains(" - ") || it.title.contains(" – ")) &&
                // Sender außerhalb des eigenen Landes (DE/AT/CH bzw. Handy-Region) nur mit bekanntem Lied (läuft auf mehreren Sendern oder in den Charts)
                (it.station.country.isEmpty() || it.station.country.uppercase() in dach || (popF[it.normalized] ?: 1) > 1 || (Radar.chartPlays[it.normalized] ?: 0) > 0) && !MixLogic.isTalkStation(it.station.tags, it.station.name) &&
                !MixLogic.isProgramTitle(it.title, LiveIndex.brands) &&
                // Letzte Notstufe (relaxed): Lied mit unbekanntem Anfang noch bis 3 Min. Sichtzeit nehmen, besser als minutenlang Stille
                (if (relaxed && !LiveIndex.sinceKnown(it, t)) t - (it.since + LiveIndex.UNKNOWN_AGE) < 180_000L else !almostOver(it, t)) &&
                (anyMusic || relaxed || LiveIndex.sinceKnown(it, t)) &&   // nur Lieder, deren Anfang bekannt ist (sonst evtl. mittendrin)
                !MixLogic.disliked(it.title, noSongs, noArtists)   // Daumen runter
        }
        // Eigenes Land zuerst (auch bei "Weltweit"): Ausland nur, wenn im Heimatland gerade gar nichts Passendes läuft (lieber ein Wiederholungslied von zu Hause als ein Sender aus dem Ausland)
        val pool = pool0.filter { it.station.country.isNotEmpty() && it.station.country.uppercase() in dach }.let { home ->
            if (home.isEmpty()) pool0 else pool0.filter { it.station.country.isEmpty() || it.station.country.uppercase() in dach }
        }
        fun ok(key: String, norm: String = key) = (allowRepeats || (key !in played && norm !in played)) && key != currentSongKey
        // Künstler nur im Künstler-Teil suchen ("ABBA - Dancing Queen" ist kein Queen-Lied)
        fun byArtist(n: LiveIndex.Now): Boolean {
            if (artistWords.isEmpty()) return false
            val a = MixLogic.artistOf(n.title)
            return artistWords.any { w -> w.all { MixLogic.hasWord(a, it) } }
        }

        fun theme(n: LiveIndex.Now) = themeWords?.containsMatchIn(n.title) == true
        // Schnell über den Wort-Index statt jedes Lied mit jedem laufenden Titel zu vergleichen
        val poolIds = pool.mapTo(HashSet()) { it.station.id }
        fun liveOf(l: List<LiveIndex.Song>) = l.flatMap { sg -> LiveIndex.matching(sg).filter { it.station.id in poolIds }.map { it to sg.key } }
            .distinctBy { it.first.station.id }
            .filter { (n, k) -> ok(k, n.normalized) }
        // Playlist: zuerst ihre eigenen Lieder, dann das Ersatz-Genre
        val fromPrimary = if (isPlaylist) liveOf(primary) else emptyList()
        if (onlyPrimary) return fromPrimary.filter { (n, _) -> !Ads.likely(context, n.station.id, n.station.url) && isNew(n, allowRepeats) }
            .sortedBy { (n, _) -> t - n.since }.take(limit).map { Choice(it.first, it.second) }
        val fromList = liveOf(songs)
        // Weihnachts-Mix: nach dem Lied wählen, nicht nach dem Sender (Weihnachtssender spielen auch Normales)
        val fromGenre = pool.filter { if (themeOnly && !relaxTheme) theme(it) else (it.station.id in genreIds || theme(it)) }.map { it to it.normalized }.filter { (_, k) -> ok(k) }
        val fromArtist = if (strict) emptyList() else pool.filter { n -> byArtist(n) }
            .map { it to it.normalized }.filter { (_, k) -> ok(k) }
        // Irgendeine Musik nur bei offenen Mixen (Charts, Mein Mix): sonst liefe im Rock-Mix plötzlich Schlager
        val fromAny = if ((anyMusic && !focused) || (rescue && !themeOnly)) pool.map { it to it.normalized }.filter { (_, k) -> ok(k) } else emptyList()

        // Bekanntheit: läuft auf vielen Sendern, steht weit oben in der Liste oder ist von einem bekannten Künstler
        val pop = LiveIndex.popularity()
        val rank = HashMap<String, Int>().also { m -> songs.forEachIndexed { i, sg -> m.putIfAbsent(sg.key, i) } }
        // Sender, bei denen beim Umschalten Werbung kommt, nur nehmen, wenn es gar nicht anders geht
        fun noAds(l: List<Pair<LiveIndex.Now, String>>) = l.filter { (n, _) -> !Ads.likely(context, n.station.id, n.station.url) && !adBad(n.station.id) && !Radar.talking(n.station.id) }
        val tiers = listOf(fromPrimary, fromList, fromGenre, fromArtist, fromAny)
        // Beim Casten nur Sender mit https (andere lassen sich nicht casten, Weiterleiten über den Server gibt es nicht)
        fun castable(l: List<Pair<LiveIndex.Now, String>>) = if (Cast.active) l.filter { (n, _) -> Cast.isHttps(n.station.url) } else l
        // Bekannte Lieder vor werbefreien Sendern: Werbung bremst die Bewertung, Vorhören fängt sie ab
        val lists = tiers.map { castable(it.filter { (n, _) -> !adBad(n.station.id) && !Radar.talking(n.station.id) }) } + tiers.map { castable(it) }
        // Warteschlange: alle Stufen zusammen (sonst kommt nur die erste nicht leere, oft nur 1 Eintrag)
        val list = (if (merge) lists.flatten().distinctBy { it.first.station.id }.takeIf { it.isNotEmpty() }
            else lists.firstOrNull { it.isNotEmpty() }) ?: return emptyList()
        // Bewertung einmal je Eintrag ausrechnen (nicht bei jedem Vergleich der Sortierung neu)
        return list.map { (n, key) ->
                // Bekannte Lieder deutlich bevorzugen: läuft auf vielen Sendern, oft gespielt heute, weit oben in der Liste
                val many = ((pop[n.normalized] ?: 1) - 1).coerceAtMost(6) * 100_000L
                // Gerade oft im Radio = aktuell und bekannt. Bei Ära-Mixen (80er, Oldies …) zählt das nicht,
                // dort entscheidet die Liste des Mixes, sonst kämen nur die paar Dauerbrenner, die heute noch laufen.
                val played = if (eraMix) 0L else (Radar.chartPlays[n.normalized] ?: 0).coerceAtMost(300) * 3_000L
                val top = rank[key]?.let { (100 - it).coerceAtLeast(0) * 2_000L } ?: 0L
                val knownArtist = if (byArtist(n)) 90_000L else 0L
                // Unbekannte Lieder (nur auf einem Sender, nicht in den Charts) hinter bekannte: Betreiber will bekannte Hits
                val unknown = if (!eraMix && (pop[n.normalized] ?: 1) <= 1 && (Radar.chartPlays[n.normalized] ?: 0) == 0 && rank[key] == null && !byArtist(n)) 180_000L else 0L
                // Frisch angefangen zählt; fast vorbei (über 3 Min.) und Sender mit Vorab-Werbung rutschen nach hinten
                val age = t - n.since
                // Wenig Rest (unter 2,5 Min.): deutlich nach hinten, damit nicht nach einer Minute schon wieder gesprungen wird
                val left = MixLogic.leftMs(age, Covers.byKey(n.normalized)?.durMs ?: 0L)
                val short = if (left != null && left < 150_000L) 240_000L else 0L
                // Sender, die beim Umschalten lange brauchen (Lücke), nach hinten
                val slow = startDelay(n.station.id).let { d -> if (d > 6_000L) 400_000L else if (d > 3_000L) d * 40 else if (d in 1L..2_500L) -120_000L else 0L }   // schnelle Sender (unter 2,5 s bis zum Ton) zuerst: kein Warten beim Umschalten
                // Heimat bevorzugen: Sender aus dem Ausland (Land bekannt, nicht DE/AT/CH) rutschen nach hinten
                val foreign = n.station.country.let { c -> if (c.isEmpty()) 400_000L else if (c !in Region.home()) 900_000L else 0L }
                Triple(n, key, foreign + adScore(n.station.id) * 60_000L + adBucketScore(n.station.id) * 60_000L + age + slow + short + (if (age > 180_000L) 300_000L else 0L) +
                    (if (Ads.duration(context, n.station.id) > 0) 120_000L else 0L) + unknown - many - played - top - knownArtist)
            }.sortedBy { it.third }.asSequence().filter { isNew(it.first, allowRepeats) }
            .distinctBy { it.second }.distinctBy { MixLogic.stationBaseName(it.first.station.name) }
            .take(limit).map { Choice(it.first, it.second) }.toList()
    }

    // ---------- Wiedergabeliste: "Als Nächstes" zeigen, antippen springt hin ----------

    /** Nach dem aktuellen Sender die nächsten passenden Hits einreihen (ohne das laufende Lied zu stören). */
    private var refreshing = false

    private suspend fun refreshQueue() {
        if (refreshing || job?.isActive != true) return
        refreshing = true
        try { refreshQueueNow() } finally { refreshing = false }
    }

    private suspend fun refreshQueueNow() {
        val g = gen
        // Zuerst die echten nächsten Hits (frisch angefangen). Das sind oft nur 1–2 (besonders bei Themen-Mixen wie
        // Weihnachten), dann zeigte Android Auto nur einen Eintrag: mit weiteren passenden Sendern auffüllen,
        // auf denen gerade Musik läuft (Anfang unbekannt oder schon weiter) – antippen geht trotzdem.
        val next = withContext(Dispatchers.Default) {
            val best = ranked(limit = QUEUE_SIZE, merge = true)
            if (best.size >= QUEUE_SIZE) best
            else (best + ranked(allowRepeats = true, limit = QUEUE_SIZE * 2, relaxed = true, merge = true))
                .distinctBy { it.now.station.id }.distinctBy { MixLogic.stationBaseName(it.now.station.name) }.take(QUEUE_SIZE)
        }
        // Inzwischen gestoppt oder anderer Mix: nichts mehr einreihen
        if (g != gen || job?.isActive != true) return
        val p = player() ?: return
        if (p.mediaItemCount == 0) return
        val idx = p.currentMediaItemIndex
        val items = next.map { c ->
            Covers.dress(c.now.station.toEntry(c.now.title)).toMediaItem().let { m ->
                val extras = Bundle(m.mediaMetadata.extras ?: Bundle.EMPTY).apply { putString("hm_title", c.now.title) }
                m.buildUpon().setMediaMetadata(m.mediaMetadata.buildUpon().setExtras(extras).build()).build()
            }
        }
        queued = next.associateBy { "st:" + it.now.station.id }
        prefs(context).edit().putString("nextup", next.firstOrNull { it.now.station.id != currentStationId }?.now?.title?.let { Text.clean(it) }).apply()
        // Gleiche Vorschau wie schon in der Liste (gleiche Sender, Lieder, Bilder): nichts anfassen.
        // Sonst bauen Android Auto, Benachrichtigung und Widget alle 20 s alles neu auf.
        fun sig(m: MediaItem) = listOf(m.mediaId, m.mediaMetadata.extras?.getString("hm_title"), m.mediaMetadata.artworkUri?.toString(), m.mediaMetadata.title?.toString())
        // Verlauf: die letzten Sender/Lieder vor dem laufenden (wie bei einem Player: zurück und antippen)
        val past = history.toList().filter { !Cast.active || Cast.isHttps(it.url) }.takeLast(3).map { st ->
            val m = Covers.dress(st.toEntry(pastTitles[st.id])).toMediaItem()
            m.buildUpon().setMediaId("past:" + st.id).build()
        }
        if (idx == past.size && items.isNotEmpty() && p.mediaItemCount == past.size + items.size + 1 &&
            past.indices.all { sig(past[it]) == sig(p.getMediaItemAt(it)) } &&
            items.indices.all { sig(items[it]) == sig(p.getMediaItemAt(past.size + 1 + it)) }) return
        if (p.mediaItemCount > idx + 1) p.removeMediaItems(idx + 1, p.mediaItemCount)
        if (idx > 0) p.removeMediaItems(0, idx)
        // In der Liste mit Liedtitel und Sender anzeigen
        if (items.isNotEmpty()) p.addMediaItems(items)
        if (past.isNotEmpty()) p.addMediaItems(0, past)
    }

    private val QUEUE_SIZE = 30

    private var queued: Map<String, Choice> = emptyMap()

    /** Nutzer hat in der Wiedergabeliste getippt oder "Weiter" im Auto gedrückt: das ist jetzt der laufende Hit. */
    fun onJump(mediaId: String) {
        if (mediaId.startsWith("past:")) { goBack(mediaId.removePrefix("past:")); return }
        val c = queued[mediaId] ?: return
        if (c.now.station.id == currentStationId) return
        commit(c)
        switchedAt = System.currentTimeMillis()
        confirmed = false
        waitingForNext = false
        scope.launch { delay(1_500); refreshQueue() }
    }

    private fun switchTo(item: MediaItem) {
        switchedAt = System.currentTimeMillis()
        confirmed = false
        val p = player() ?: return
        // Läuft gerade Ton (z. B. "Weiter" oder Daumen runter): kurz ausblenden (~0,15 s), dann erst umschalten
        val loud = !Cast.active && p.isPlaying && !muted() && p.volume > 0.05f
        if (!loud) { doSwitch(p, item); return }
        fadeJob?.cancel()
        val from = p.volume
        fadeJob = scope.launch {
            try { for (i in 4 downTo 1) { p.volume = from * i / 5f; delay(30) } } catch (_: Exception) {}
            doSwitch(p, item)
        }
    }

    private fun doSwitch(p: Player, item: MediaItem) {
        p.setMediaItem(prepareItem(item))
        scope.launch { delay(1_500); refreshQueue() }
        p.prepare()
        // Bei Anruf/Sprachaufnahme (Audiofokus weg) nicht dazwischenfunken: der Sender startet, sobald der Fokus zurück ist
        if (p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) p.play()
        fadeIn(p)
    }

    private var fadeJob: Job? = null

    /** Weicher Wechsel: leise starten und in ~0,6 s hochblenden, sobald der neue Sender spielt (kein Knacken, kein Anriss). */
    private fun fadeIn(p: Player) {
        fadeJob?.cancel()
        if (Cast.active) return   // beim Casten ist die Lautstärke die des Lautsprechers: nicht anfassen
        try { p.volume = 0f } catch (_: Exception) { return }
        val sid = currentStationId
        fadeJob = scope.launch {
            try {
                val start = System.currentTimeMillis()
                while (!p.isPlaying && System.currentTimeMillis() - start < 10_000L) delay(100)
                // Merken, wie lange der Sender gebraucht hat (langsame kommen künftig seltener dran)
                if (sid != null) rememberStart(sid, if (p.isPlaying) System.currentTimeMillis() - start else 10_000L)
                delay(250)
                for (i in 1..10) {
                    if (muted()) return@launch   // Werbung/Ansage: die Stummschaltung übernimmt
                    p.volume = targetVolume() * i / 10f
                    delay(60)
                }
            } finally {
                val target = targetVolume()
                if (!muted() && p.volume < target) try { p.volume = target } catch (_: Exception) {}
            }
        }
    }
}
