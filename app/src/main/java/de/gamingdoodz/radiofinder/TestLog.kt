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
}
