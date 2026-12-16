package de.gamingdoodz.radiofinder

import android.content.Context

/**
 * Versteckter Testmodus (7x auf die Versionsnummer tippen): schickt ein reines Text-Protokoll
 * (Uhrzeit, Sender, Titel, Ton-Status, Wechselgrund) an den Hitradar-Server. Kein Ton, keine Standortdaten.
 * Abrufbar nur mit dem zufälligen Code, den das Handy beim Einschalten erzeugt.
 */
object TestLog {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("testlog", Context.MODE_PRIVATE)
    @Volatile private var code: String? = null
    @Volatile private var loaded = false
    private val buffer = StringBuilder()
    private var lastFlush = 0L

    fun code(c: Context): String? {
        if (!loaded) { code = prefs(c).getString("code", null)?.takeIf { it.length >= 8 }; loaded = true }
        return code
    }

    fun on(c: Context) = code(c) != null

    /** Ein-/ausschalten; liefert den Code beim Einschalten, sonst null. */
    fun toggle(c: Context): String? {
        if (on(c)) { prefs(c).edit().remove("code").apply(); code = null; synchronized(buffer) { buffer.setLength(0) }; return null }
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = java.security.SecureRandom()
        val n = (1..10).map { chars[r.nextInt(chars.length)] }.joinToString("")
        prefs(c).edit().putString("code", n).apply(); code = n; loaded = true
        add(c, "--- Testmodus an, Version ${runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrDefault("?")} ---")
        return n
    }

    /** Selbsttest läuft: Wiedergabe stumm (Auswertung hört trotzdem mit). */
    @Volatile var silent = false
    @Volatile var running = false

    private val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.GERMANY)

    fun add(c: Context, line: String) {
        val cd = code(c) ?: return
        android.util.Log.i("HRTEST", line.take(250))
        val now = System.currentTimeMillis()
        val flush: String? = synchronized(buffer) {
            buffer.append(line.replace('\n', ' ').take(250)).append('\n')
            if (buffer.length > 4000) buffer.delete(0, buffer.length - 4000)
            if (now - lastFlush >= 45_000L || buffer.length > 1800) { lastFlush = now; buffer.toString().also { buffer.setLength(0) } } else null
        }
        if (flush != null) Thread { Radar.sendTestLog(cd, flush) }.start()
    }

    fun stamp(): String = fmt.format(java.util.Date())

    // ---------- Auswertung am Ende des Selbsttests (nur Zahlen) ----------
    private val reasons = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var samples = 0; private var mutedN = 0; private var talkN = 0; private var pausedN = 0
    private var quietRun = 0; private var quietMax = 0
    private var picks = 0; private var picksDach = 0; private var picksForeign = 0; private var picksKnown = 0
    private var picksNoCountry = 0; private var picksNoCover = 0; private var picksNoStart = 0; private var picksBad = 0
    private val countries = java.util.concurrent.ConcurrentHashMap<String, Int>()

    // Einstieg: Sprache/Stille in den ersten 45 s nach jedem Sender-Wechsel (Werbung beim Draufschalten)
    private var jAt = 0L; private var jName = ""; private var jSecs = 0; private var jOpen = false
    private var jCtx: Context? = null
    private var joins = 0; private var joinsHit = 0; private var joinSecsSum = 0
    private val joinNames = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun joinStart(c: Context, name: String) {
        joinEnd(c); jCtx = c.applicationContext
        jAt = System.currentTimeMillis(); jName = name; jSecs = 0; jOpen = true
    }

    fun joinSample(c: Context, muted: Boolean, talk: Boolean, step: Int = 3) {
        if (!jOpen) return
        if (muted || talk) jSecs += step
        if (System.currentTimeMillis() - jAt >= 45_000L) joinEnd(c)
    }

    private fun joinEnd(c: Context) {
        if (!jOpen) return
        jOpen = false
        joins++
        val hit = jSecs >= 6
        if (hit) { joinsHit++; joinSecsSum += jSecs; joinNames[jName] = (joinNames[jName] ?: 0) + 1 }
        add(c, "EINSTIEG $jName | Sprache/Stille in den ersten 45 s: ${if (hit) "JA, ca. $jSecs s" else "nein ($jSecs s)"}")
    }

    private var statsSince = System.currentTimeMillis()
    fun resetStats() {
        statsSince = System.currentTimeMillis()
        joins = 0; joinsHit = 0; joinSecsSum = 0; joinNames.clear(); jOpen = false
        reasons.clear(); countries.clear()
        samples = 0; mutedN = 0; talkN = 0; pausedN = 0; quietRun = 0; quietMax = 0
        picks = 0; picksDach = 0; picksForeign = 0; picksNoCountry = 0; picksKnown = 0; picksNoCover = 0; picksNoStart = 0; picksBad = 0
    }

    /** Alle 2 s im Selbsttest: stumm / Sprache erkannt / nicht spielend; längste Stille am Stück. */
    fun sample(muted: Boolean, talk: Boolean, paused: Boolean, step: Int = 2) {
        // Alltags-Protokoll (ohne Selbsttest): alle 30 Min eine Zusammenfassung, dann Zähler neu
        val c = jCtx
        if (!running && c != null && samples > 0 && System.currentTimeMillis() - statsSince > 30 * 60_000L) { add(c, summary()); resetStats() }
        samples++
        if (muted) mutedN++
        if (talk) talkN++
        if (paused) pausedN++
        if (muted || paused) { quietRun += step / 2; if (quietRun > quietMax) quietMax = quietRun } else quietRun = 0
    }

    fun reason(why: String) { val k = why.substringBefore(":").take(30); reasons[k] = (reasons[k] ?: 0) + 1 }

    fun pick(country: String, known: Boolean, hasCover: Boolean, startKnown: Boolean, bad: Boolean) {
        picks++
        val c = country.uppercase().ifEmpty { "?" }
        countries[c] = (countries[c] ?: 0) + 1
        if (c.uppercase() in Region.home()) picksDach++ else if (c != "?") picksForeign++ else picksNoCountry++
        if (known) picksKnown++
        if (!hasCover) picksNoCover++
        if (!startKnown) picksNoStart++
        if (bad) picksBad++
    }

    fun summary(): String {
        fun pct(a: Int, b: Int) = if (b <= 0) "-" else "${a * 100 / b} %"
        val r = reasons.entries.sortedByDescending { it.value }.take(6).joinToString(", ") { "${it.key} ${it.value}" }
        val l = countries.entries.sortedByDescending { it.value }.take(6).joinToString(", ") { "${it.key} ${it.value}" }
        jCtx?.let { joinEnd(it) }
        val jn = joinNames.entries.sortedByDescending { it.value }.take(5).joinToString(", ") { "${it.key} ${it.value}x" }
        val ein = "Einstieg: Werbung/Sprache bei $joinsHit von $joins Sendern (${pct(joinsHit, joins)}), im Mittel ${if (joinsHit > 0) joinSecsSum / joinsHit else 0} s" + (if (jn.isNotEmpty()) " [$jn]" else "")
        return "ZUSAMMENFASSUNG $ein | Messpunkte $samples | stumm ${pct(mutedN, samples)} | Sprache erkannt ${pct(talkN, samples)} | nicht spielend ${pct(pausedN, samples)} | " +
            "längste Stille ${quietMax * 2} s | Wahlen $picks: DACH ${pct(picksDach, picks)}, Ausland ${pct(picksForeign, picks)}, Land unbekannt ${pct(picksNoCountry, picks)}, bekannt ${pct(picksKnown, picks)}, ohne Cover ${pct(picksNoCover, picks)}, " +
            "Anfang unbekannt ${pct(picksNoStart, picks)}, auffällig ${pct(picksBad, picks)} | Länder: $l | Wechselgründe: $r"
    }
}
