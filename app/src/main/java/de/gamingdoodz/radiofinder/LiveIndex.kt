package de.gamingdoodz.radiofinder

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/**
 * Merkt sich, was gerade auf welchem Sender läuft (ein paar Minuten lang).
 * Damit kommen Suchergebnisse sofort, und Chart-Songs bekommen "LIVE".
 */
object LiveIndex {
    /** time = zuletzt gesehen, since = seit wann dieser Titel auf dem Sender läuft. */
    class Now(val station: Station, val title: String, val time: Long, val since: Long, norm: String? = null) {
        val normalized: String = norm ?: Scanner.normalize(title)
    }

    /** Ein Song zum Wiedererkennen im Radio (Titel- und Künstlerwörter). */
    class Song(val entry: Entry) {
        val titleWords = Scanner.words(
            entry.title.replace(BRACKETS, " ").substringBefore(" - ")
        ).filter { it.length >= 2 }
        private val artistWords = Scanner.words(entry.subtitle).filter { it.length >= 3 }
        val key: String = titleWords.joinToString(" ")

        /** Ganze Wörter vergleichen (kurze genau): sonst passte z. B. das Lied "Up" zu jedem Titel mit "superstar". */
        fun matches(normalizedRadioTitle: String): Boolean =
            titleWords.isNotEmpty() && titleWords.all { MixLogic.hasWord(normalizedRadioTitle, it) } &&
                (artistWords.isEmpty() || artistWords.any { MixLogic.hasWord(normalizedRadioTitle, it) })
    }

    /** Klammern im Titel (Remix, feat. …) – einmal anlegen statt bei jedem Vergleich neu. */
    private val BRACKETS = Regex("\\(.*?\\)|\\[.*?\\]")
    private const val MAX_AGE = 4 * 60_000L
    private const val PRUNE_AGE = 20 * 60_000L
    /** Lieder mit unbekanntem Anfang gelten als 30 Minuten alt. */
    const val UNKNOWN_AGE = 30 * 60_000L

    fun sinceKnown(n: Now, t: Long = System.currentTimeMillis()) = t - n.since < UNKNOWN_AGE - 60_000L

    /** Anfang unbekannt: so lange läuft das Lied mindestens (seit wir/der Server es zuerst gesehen haben). */
    fun minRunning(n: Now, t: Long = System.currentTimeMillis()): Long =
        if (sinceKnown(n, t)) t - n.since else (t - (n.since + UNKNOWN_AGE)).coerceAtLeast(0L)
    private val map = ConcurrentHashMap<String, Now>()
    private val refreshLock = Mutex()
    @Volatile var lastRefresh = 0L
        private set

    fun clear() { map.clear(); rebuild() }

    /** Titel aus dem laufenden Stream übernehmen (Sender ist schon bekannt). */
    /** startMs > 0: Liedanfang selbst gehört (sekundengenau). 0 = unbekannt (erster Titel nach dem Einschalten). */
    fun titleFromStream(stationId: String, title: String, startMs: Long = 0L, fallback: Station? = null) {
        // Sender noch nicht bekannt (z. B. per Suche gefunden, anderes Land): den gerade gehörten trotzdem aufnehmen,
        // damit "Läuft jetzt auf …" in Charts/Suche stimmt und man das Lied direkt hören kann
        val station = map[stationId]?.station ?: fallback ?: return
        put(station, title, startMs)
    }

    /**
     * Titel gesehen (eigene Abfrage, Stream). Liedanfang: wie bisher, wenn es dasselbe Lied ist; ein beobachteter
     * Wechsel = ungefähr zwischen den beiden Abfragen; zum ersten Mal gesehen = unbekannt (es läuft vielleicht schon lange).
     */
    /** Markennamen aller bekannten Sender (zum Erkennen von "RADIO BOB - Classic Rock" als Sendername statt Lied). */
    val brands: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sendername/Programm statt Lied: " - " ersetzen, damit es nirgends als Lied zählt (Mix, Suche, Charts). */
    private fun clean(s: Station, raw: String): String {
        if (brands.size < 5000) MixLogic.stationBrands(s.name).forEach { brands.add(it) }
        val t = Text.clean(raw)
        return if (MixLogic.isProgramTitle(t, brands) || MixLogic.isStationJingle(t, s.name)) t.replace(" - ", " · ").replace(" – ", " · ") else t
    }

    fun put(s: Station, raw: String, startMs: Long = 0L, sinceMs: Long = 0L) {
        val title = clean(s, raw)
        val t = System.currentTimeMillis()
        val old = map[s.id]?.takeIf { t - it.time < MAX_AGE }
        val norm = Scanner.normalize(title)
        val since = when {
            startMs in 1..t -> startMs
            sinceMs in 1..t -> sinceMs
            old != null && (old.title == title || MixLogic.sameSong(old.normalized, norm)) -> old.since
            old != null && LiveIndex.isMusic(old.title) || old != null && t - old.time < 30_000L -> old.time + (t - old.time) / 2
            old != null -> old.time   // vorher Moderation/Werbung: Lied fing danach an
            else -> t - UNKNOWN_AGE
        }
        map[s.id] = Now(s, title, t, since, norm)
        // Kein Neuberechnen hier: einzelne Treffer stehen sofort über get() bereit,
        // die großen Listen werden beim nächsten Abgleich im Hintergrund erneuert
    }

    /** Vom Server: since = seit wann der Titel dort läuft. */
    fun putRemote(s: Station, raw: String, sinceMs: Long, seenMs: Long = 0L) {
        val title = clean(s, raw)
        val now = System.currentTimeMillis()
        // Zeitpunkt, an dem der Server den Titel zuletzt gesehen hat (nicht wann wir ihn geholt haben)
        val t = if (seenMs in 1..now) seenMs else now
        val old = map[s.id]
        if (old != null && old.time > t) return
        // sinceMs < 0 (oder 0 = nicht mitgeschickt): Anfang unbekannt -> als "läuft schon lange" behandeln (wird nicht als frisches Lied gewählt).
        // Kleiner als -1: der Server hat das Lied zu -sinceMs zuerst gesehen (= läuft mindestens seitdem)
        val firstSeen = if (sinceMs < -1L && -sinceMs <= t) -sinceMs else t
        val since = if (old != null && old.title == title && t - old.time < MAX_AGE) {
            val oldKnown = sinceKnown(old, now)
            when {
                // Genauer Anfang vom Server: nehmen, außer wir kennen ihn selbst schon genau
                sinceMs > 0 -> if (oldKnown) minOf(old.since, sinceMs) else sinceMs
                // Server weiß den Anfang nicht: einen genau bekannten eigenen Wert behalten
                sinceMs < -1L -> if (oldKnown) old.since else minOf(old.since, firstSeen - UNKNOWN_AGE)
                else -> old.since
            }
        } else if (sinceMs in 1..t) sinceMs
        // Server kennt den Anfang nicht: unbekannt lassen. (Eine Schätzung aus unseren Abgleich-Zeiten lag beim Nachmessen
        // mit echten Sendern im Mittel 60 s zu spät, weil der Server den Sender nicht bei jedem Abgleich neu abfragt.)
        else firstSeen - UNKNOWN_AGE
        map[s.id] = Now(old?.station ?: s, title, t, since)
    }

    /**
     * Server meldet: Titel auf diesem Sender unverändert, zuletzt gesehen zu seenMs.
     * Nur die Zeit erneuern (ohne Titel neu zu bereinigen und zu zerlegen). Spart bei tausenden Sendern viel Rechenzeit.
     */
    fun touchRemote(s: Station, raw: String, sinceMs: Long, seenMs: Long) {
        val old = map[s.id] ?: return putRemote(s, raw, sinceMs, seenMs)
        val now = System.currentTimeMillis()
        val t = if (seenMs in 1..now) seenMs else now
        if (old.time >= t) return
        // Lange nichts gehört: wie bisher komplett übernehmen (Liedanfang neu bestimmen)
        if (t - old.time >= MAX_AGE) return putRemote(s, raw, sinceMs, seenMs)
        map[s.id] = Now(old.station, old.title, t, old.since, old.normalized)
    }

    /** Ein Liedtitel sieht meist so aus: "Künstler - Titel". Sendungen, Nachrichten, Werbung nicht (Regeln in [MixLogic.isMusicTitle]). */
    fun isMusic(title: String) = MixLogic.isMusicTitle(title)

    fun get(stationId: String): Now? = map[stationId]?.takeIf { System.currentTimeMillis() - it.time < MAX_AGE }

    fun isFresh(s: Station) = map[s.id]?.let { System.currentTimeMillis() - it.time < MAX_AGE } == true

    /** Wie viele Sender spielen dieses Lied gerade? Bekannte Hits laufen auf vielen gleichzeitig. */
    /** Nach einem Server-Abgleich: Zwischenspeicher leeren. */
    /** Zählt jede Änderung. Zwischenspeicher gelten, bis sich etwas ändert (höchstens 30 s). */
    @Volatile private var gen = 0L

    /** Bekannt (viele Sender, oft gespielt) und gerade erst angefangen = höher. Fast vorbei = tiefer. */
    internal fun score(n: Now, pop: Map<String, Int>, t: Long): Long {
        val age = t - n.since
        val plays = Radar.chartPlays[n.normalized] ?: 0
        val c = n.station.country.uppercase()
        // Heimat vorne (DE/AT/CH/LI/LU), Ausland nach hinten; unbekannte Nischen-Titel (kein Chart, nur ein Sender) nach hinten
        val home = if (c.isEmpty()) 0L else if (c in Region.home() || c == "LU") 300_000L + (if (c == Region.country()) 100_000L else 0L) else if (c in Region.related()) -300_000L else if (plays == 0) -1_500_000L else -300_000L
        val niche = if (plays == 0 && (pop[n.normalized] ?: 1) <= 1) -200_000L else 0L
        return ((pop[n.normalized] ?: 1) - 1).coerceAtMost(6) * 60_000L +
            plays.coerceAtMost(200) * 1_500L + home + niche -
            age - (if (age > 180_000L) 300_000L else 0L)
    }

    /** Nach einem Server-Abgleich: Zwischenspeicher neu berechnen lassen. */
    fun invalidate() { gen++ }

    /** Alles vorberechnen (im Hintergrund aufrufen, damit die Anzeige nicht ruckelt). */
    fun warm() { fresh(); popularity(); index(); topMusic() }

    /**
     * Nach einem Server-Abgleich (im Hintergrund): alle Listen neu berechnen und dann auf einen Schlag
     * austauschen. So muss die Anzeige nie selbst rechnen und ruckelt nicht.
     */
    fun rebuild() {
        val t = System.currentTimeMillis()
        // Alte Einträge wegwerfen, sonst wächst die Liste den ganzen Tag (Speicher)
        map.values.removeAll { t - it.time > PRUNE_AGE }
        val f = map.values.filter { t - it.time < MAX_AGE }
        val pop = f.groupingBy { it.normalized }.eachCount()
        val m = HashMap<String, MutableList<Now>>()
        for (n in f) for (w in n.normalized.split(' ')) if (w.length >= 2) m.getOrPut(w) { mutableListOf() }.add(n)
        val top = f.filter { isMusic(it.title) }
            .sortedByDescending { score(it, pop, t) }
            .distinctBy { it.normalized }.take(300)
        val g = gen + 1
        freshCache = Cache(g, t, f)
        popCache = Cache(g, t, pop)
        topCache = Cache(g, t, top)
        wordIndex = f to m
        gen = g
    }

    private class Cache<T>(val gen: Long, val at: Long, val value: T)
    @Volatile private var freshCache: Cache<List<Now>>? = null
    @Volatile private var popCache: Cache<Map<String, Int>>? = null
    @Volatile private var topCache: Cache<List<Now>>? = null

    private fun <T> valid(c: Cache<T>?): T? {
        if (c == null) return null
        return if (c.gen == gen && System.currentTimeMillis() - c.at < 330_000) c.value else null
    }

    /** Alles, was gerade läuft. */
    fun fresh(): List<Now> {
        valid(freshCache)?.let { return it }
        val g = gen
        val t = System.currentTimeMillis()
        return map.values.filter { t - it.time < MAX_AGE }.also { freshCache = Cache(g, t, it) }
    }

    /** Wie viele Sender spielen dieses Lied gerade? Bekannte Hits laufen auf vielen gleichzeitig. */
    fun popularity(): Map<String, Int> {
        valid(popCache)?.let { return it }
        val g = gen
        return fresh().groupingBy { it.normalized }.eachCount().also { popCache = Cache(g, System.currentTimeMillis(), it) }
    }

    /** Laufende Lieder: bekannte zuerst, dann frisch angefangene (je Lied nur einmal). */
    /** Lied ist gleich zu Ende (weniger als 1 Minute übrig, oder ohne bekannte Länge schon über 4 Minuten). */
    /** Lieder, die laut Prüfung beim Antippen schon vorbei waren (Sender + Titel): 15 Min. lang überall ausblenden. */
    private val dead = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun markDead(n: Now) { dead[n.station.id + "|" + n.normalized] = System.currentTimeMillis(); gen++ }
    private fun isDead(n: Now, t: Long): Boolean = dead.isNotEmpty() && (dead[n.station.id + "|" + n.normalized]?.let { t - it < 15 * 60_000L } == true)

    /** Mindest-Restzeit, damit ein Lied als antippbar live gilt (Regler "Live-Karten"). */
    @Volatile var cardMarginMs = 90_000L

    fun endingSoon(n: Now, t: Long = System.currentTimeMillis(), marginMs: Long = 60_000L): Boolean {
        if (isDead(n, t)) return true
        if (!sinceKnown(n, t)) return false     // Anfang unbekannt: nicht als "fast vorbei" werten
        val age = t - n.since
        val dur = Covers.byKey(n.normalized)?.durMs ?: 0L
        return if (dur > 0) dur - age < marginMs else age > 4 * 60_000L
    }

    fun topMusic(): List<Now> {
        valid(topCache)?.let { return it }
        val g = gen
        val pop = popularity()
        val t = System.currentTimeMillis()
        return fresh().filter { isMusic(it.title) && !endingSoon(it, t) && !MixLogic.isTalkStation(it.station.tags, it.station.name) }
            .sortedByDescending { score(it, pop, t) }
            .distinctBy { it.normalized }
            .take(300)
            .also { topCache = Cache(g, System.currentTimeMillis(), it) }
    }

    /**
     * Was läuft gerade passend zur Suche? Ganze Wörter und Wortanfänge; findet das nichts, auch mit kleinen
     * Tippfehlern. Neueste Lieder zuerst (frisch angefangen = am besten zum Hören).
     */
    fun find(query: String): List<Now> {
        val words = Scanner.words(query)
        if (words.isEmpty()) return emptyList()
        // Schnell über den Wort-Index: jedes Suchwort nur mit den verschiedenen Wörtern vergleichen, nicht mit 8.000 Titeln
        fun viaIndex(fuzzy: Boolean): List<Now> {
            if (words.any { it.length < 2 }) return emptyList()
            val idx = index()
            var result: Set<Now>? = null
            for (q in words) {
                val set = HashSet<Now>()
                for ((k, l) in idx) if (MixLogic.wordMatches(q, k, fuzzy)) set.addAll(l)
                result = result?.let { r -> r.filterTo(HashSet()) { it in set } } ?: set
                if (result.isEmpty()) return emptyList()
            }
            return result?.toList().orEmpty()
        }
        // Sonderfälle (zusammengeschrieben "radio7"/"acdc", Ein-Buchstaben-Wörter): alle Titel durchgehen, vor Tippfehlern
        val hits = viaIndex(false).ifEmpty { fresh().filter { MixLogic.searchMatches(it.normalized, words) } }
            .ifEmpty { viaIndex(true) }
        val home = Region.home()
        return hits.sortedWith(compareByDescending<Now> { it.station.country.uppercase() in home }.thenByDescending { it.since })
    }

    /** Läuft dieser Song (Titel + Künstler) gerade irgendwo? */
    fun findSong(title: String, artist: String): Now? = findSongs(title, artist).firstOrNull()

    /** Wort -> laufende Titel mit diesem Wort. Damit muss nicht jedes Mal über alle 8.000 Einträge gesucht werden. */
    @Volatile private var wordIndex: Pair<List<Now>, Map<String, List<Now>>>? = null

    private fun index(): Map<String, List<Now>> {
        val list = fresh()
        wordIndex?.let { (l, m) -> if (l === list) return m }
        val m = HashMap<String, MutableList<Now>>()
        for (n in list) for (w in n.normalized.split(' ')) if (w.length >= 2) m.getOrPut(w) { mutableListOf() }.add(n)
        wordIndex = list to m
        return m
    }

    /** Alle laufenden Titel, die zu diesem Song passen (schnell über den Wort-Index). */
    fun matching(song: Song): List<Now> {
        if (song.titleWords.isEmpty()) return emptyList()
        val idx = index()
        val candidates = song.titleWords.map { idx[it].orEmpty() }.minByOrNull { it.size } ?: return emptyList()
        return candidates.filter { song.matches(it.normalized) }
    }

    /** Alle Sender mit diesem Song, zuletzt angefangene zuerst. Länger als 5 Minuten = wohl schon vorbei. */
    fun findSongs(title: String, artist: String): List<Now> {
        val song = Song(Entry("", Kind.TRACK, title, artist, "", "", title))
        val words = Scanner.words(title.replace(BRACKETS, " ").substringBefore(" - ")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        val idx = index()
        // Nur Titel, die das seltenste Wort enthalten, genauer prüfen
        val candidates = words.map { idx[it].orEmpty() }.minByOrNull { it.size } ?: return emptyList()
        val t = System.currentTimeMillis()
        // "LIVE" muss stimmen: Stand höchstens 3 Min. alt und das Lied laut Länge nicht schon (fast) vorbei
        return candidates.filter { !MixLogic.isTalkStation(it.station.tags, it.station.name) && song.matches(it.normalized) && (t - it.since < 5 * 60_000L || (!sinceKnown(it, t) && t - (it.since + UNKNOWN_AGE) < (Covers.byKey(it.normalized)?.durMs?.takeIf { d -> d > 0 }?.let { d -> d - 60_000L } ?: (3 * 60_000L)))) && t - it.time < (if (sinceKnown(it, t)) 120_000L else 45_000L) && !endingSoon(it, t, cardMarginMs) }
            .sortedByDescending { it.since }
    }

    /** Aktualisiert die Liste für die angegebenen Sender (nur einmal gleichzeitig). */
    suspend fun refresh(stations: List<Station>, maxAgeMs: Long = MAX_AGE, statusOnly: Boolean = false) {
        // Server zuerst. Läuft er, nur noch bei "sofort frisch" (z. B. Weiter-Taste) selbst nachfragen
        Radar.sync()
        if (Radar.ok && maxAgeMs !in 1L..14_999L) { lastRefresh = System.currentTimeMillis(); return }
        if (!refreshLock.tryLock()) return
        try {
            val t = System.currentTimeMillis()
            val due = stations.filter { s -> map[s.id]?.let { t - it.time >= maxAgeMs } ?: true }
            Scanner.titles(due, statusOnly = statusOnly) { _, _ -> }
            lastRefresh = System.currentTimeMillis()
            // Neue Titel sofort in die Listen übernehmen (sonst sähe der Hit-Mix ohne Server minutenlang alte Daten)
            if (due.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { rebuild() }
        } finally {
            refreshLock.unlock()
        }
    }
}
