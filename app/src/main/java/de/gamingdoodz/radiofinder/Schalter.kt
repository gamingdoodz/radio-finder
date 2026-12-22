package de.gamingdoodz.radiofinder

import android.content.Context
import org.json.JSONObject

/**
 * Fernschalter: schalter.json im eigenen öffentlichen Repo gamingdoodz/hitradar-schalter (Rückfall: config/schalter.json in radio-finder) (nur der Besitzer kann es ändern).
 *  aus=true   -> App ist ganz aus (Hinweis, kein Radio, keine Server-Funktionen).
 *  drossel=1  -> Server seltener fragen (3x längere Abstände).
 *  drossel=2  -> Server-Funktionen aus, Radio läuft weiter.
 *  quellen={"jamendo":false,...} -> nur diese Quelle aus (Net.get fragt sie nicht mehr). Fehlt eine: an.
 *  Namen: jamendo, archive, verkehr, lautfm, deezer, audius, itunes, radiobrowser.
 * Ausfallsicher: Datei fehlt, GitHub down oder kaputt -> letzter bekannter Stand, sonst normal (nie aus).
 * Wird höchstens alle 15 Minuten geholt (und nur einmal je Prozess gleichzeitig).
 */
object Schalter {
    private val urls = listOf(
        "https://raw.githubusercontent.com/gamingdoodz/hitradar-schalter/main/schalter.json",
        "https://raw.githubusercontent.com/gamingdoodz/radio-finder/main/config/schalter.json",
        "https://cdn.jsdelivr.net/gh/gamingdoodz/radio-finder@main/config/schalter.json",
    )
    @Volatile var aus = false; private set
    @Volatile var drossel = 0; private set
    @Volatile var meldung = ""; private set
    /** Empfohlene Mix-Regeln (optional "regeln": {"talk":0-4,"grace":0-20,"ban":1-10} in schalter.json); fehlt es: Standardwerte. */
    @Volatile private var regeln: JSONObject? = null
    fun regel(key: String, def: Int, lo: Int, hi: Int): Int = (regeln?.optInt(key, def) ?: def).coerceIn(lo, hi)
    @Volatile private var quellen: JSONObject? = null
    private val hosts = mapOf("jamendo.com" to "jamendo", "archive.org" to "archive", "autobahn.de" to "verkehr",
        "laut.fm" to "lautfm", "deezer.com" to "deezer", "audius.co" to "audius", "apple.com" to "itunes",
        "radio-browser.info" to "radiobrowser")
    /** Quelle zu einem Host (oder null = ohne Schalter). */
    fun quelleVon(host: String): String? = hosts.entries.firstOrNull { host == it.key || host.endsWith("." + it.key) }?.value
    fun quelleAn(name: String): Boolean = quellen?.optBoolean(name, true) ?: true
    /** false = diese URL gehört zu einer abgeschalteten Quelle. */
    fun urlErlaubt(url: String): Boolean {
        val q = quellen ?: return true
        val n = quelleVon(runCatching { java.net.URL(url).host }.getOrDefault("")) ?: return true
        return q.optBoolean(n, true)
    }
    @Volatile private var geholt = 0L
    @Volatile private var geladen = false

    private fun apply(text: String): Boolean {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return false
        if (!o.has("aus") && !o.has("drossel")) return false
        aus = o.optBoolean("aus", false)
        drossel = o.optInt("drossel", 0).coerceIn(0, 2)
        meldung = o.optString("meldung", "").take(300)
        regeln = o.optJSONObject("regeln")
        quellen = o.optJSONObject("quellen")
        return true
    }

    /** Blockierend (im Hintergrund aufrufen). Gibt den aktuellen Stand zurück: true = App aus. */
    @Synchronized
    fun pruefen(context: Context, force: Boolean = false): Boolean {
        val p = context.applicationContext.getSharedPreferences("schalter", Context.MODE_PRIVATE)
        if (!geladen) { geladen = true; p.getString("json", null)?.let { apply(it) } }
        val t = System.currentTimeMillis()
        if (!force && t - geholt < 15 * 60_000L) return aus
        geholt = t
        for (u in urls) {
            val text = Net.get(u, 5000, 8000, 20_000) ?: continue
            if (apply(text)) { p.edit().putString("json", text).apply(); break }
        }
        return aus
    }
}
