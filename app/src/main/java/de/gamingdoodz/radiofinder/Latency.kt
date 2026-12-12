package de.gamingdoodz.radiofinder

import android.content.Context

/**
 * Wie viel später man einen Liedwechsel hört, als der Server ihn sieht (je Sender gemessen, nur auf dem Handy).
 * Der Server liest den Titel am "Live-Rand" des Streams, das Handy spielt ein paar Sekunden dahinter
 * (Puffer, Vorlauf des Senders). Mit diesem Versatz stimmt die Liedzeit auch beim Einschalten mitten im Lied.
 */
object Latency {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("latency", Context.MODE_PRIVATE)
    @Volatile private var avgCache: Long? = null

    /** Nachgemessen mit echten Sendern (1.12.): Server-Anfang 23 s zu spät (9 von 10 zwischen 15 und 31 s), Handy-Puffer ca. 3 s. */
    const val DEFAULT_MS = -20_000L

    /** Gemessen: selbst gehörter Liedanfang minus Anfang laut Server. Unplausible Werte werden verworfen. */
    fun record(c: Context, stationId: String, diffMs: Long) {
        // Gemessen 1.12.: der Server sieht den Wechsel rund 23 s NACH dem Datenstrom (negativ ist also normal)
        if (diffMs !in -45_000L..45_000L) return
        val p = prefs(c)
        val old = p.getLong(stationId, Long.MIN_VALUE)
        val v = if (old == Long.MIN_VALUE) diffMs else (old * 2 + diffMs) / 3
        p.edit().putLong(stationId, v).apply()
        avgCache = null
    }

    fun measured(c: Context, stationId: String) = prefs(c).contains(stationId)

    /** Versatz für diesen Sender; unbekannt = Durchschnitt aller gemessenen Sender (ab 3), sonst der gemessene Normalwert. */
    fun of(c: Context, stationId: String): Long {
        val p = prefs(c)
        val v = p.getLong(stationId, Long.MIN_VALUE)
        if (v != Long.MIN_VALUE) return v
        return avgCache ?: run {
            val all = p.all.values.mapNotNull { it as? Long }
            (if (all.size >= 3) MixLogic.median(all) else DEFAULT_MS).also { avgCache = it }
        }
    }
}
