package de.gamingdoodz.radiofinder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager

/**
 * Verkehrsmeldungen im Auto nur von Sendern der eigenen Region.
 * Region = vom Nutzer eingestelltes Bundesland, sonst grob aus dem letzten bekannten Standort (nur auf dem Handy, nie gesendet).
 */
object Verkehr {
    /** Kürzel, Name, ungefähre Mitte (Breite, Länge) – nur zum groben Zuordnen, kein Geocoder, nichts geht ins Netz. */
    val states = listOf(
        Triple("BW", "Baden-Württemberg", 48.6 to 9.0), Triple("BY", "Bayern", 48.9 to 11.5), Triple("BE", "Berlin", 52.5 to 13.4),
        Triple("BB", "Brandenburg", 52.4 to 13.0), Triple("HB", "Bremen", 53.1 to 8.8), Triple("HH", "Hamburg", 53.55 to 10.0),
        Triple("HE", "Hessen", 50.6 to 9.0), Triple("MV", "Mecklenburg-Vorpommern", 53.7 to 12.5), Triple("NI", "Niedersachsen", 52.8 to 9.4),
        Triple("NW", "Nordrhein-Westfalen", 51.5 to 7.5), Triple("RP", "Rheinland-Pfalz", 49.9 to 7.4), Triple("SL", "Saarland", 49.4 to 6.95),
        Triple("SN", "Sachsen", 51.0 to 13.3), Triple("ST", "Sachsen-Anhalt", 51.9 to 11.7), Triple("SH", "Schleswig-Holstein", 54.2 to 9.8),
        Triple("TH", "Thüringen", 50.9 to 11.0), Triple("AT", "Österreich", 47.5 to 14.5), Triple("CH", "Schweiz", 46.8 to 8.2),
    )

    /** Sender (Namensanfang) -> Länder/Bundesländer, für die er Verkehr meldet. */
    private val stations = listOf(
        "Bayern 3" to setOf("BY"), "Antenne Bayern" to setOf("BY"), "SWR3" to setOf("BW", "RP"), "hr3" to setOf("HE"),
        "WDR 2" to setOf("NW"), "NDR 2" to setOf("NI", "HH", "SH", "MV"), "MDR JUMP" to setOf("SN", "ST", "TH"),
        "Antenne Brandenburg" to setOf("BE", "BB"), "SR 1" to setOf("SL"), "Bremen Vier" to setOf("HB"),
        "Hitradio Ö3" to setOf("AT"), "Radio SRF 1" to setOf("CH"),
    )

    fun regionsOf(stationName: String?): Set<String> {
        val n = Scanner.normalize(stationName ?: return emptySet())
        return stations.firstOrNull { n.startsWith(Scanner.normalize(it.first)) }?.second ?: emptySet()
    }

    fun nameOf(key: String) = states.firstOrNull { it.first == key }?.second ?: ""

    /** Eingestelltes Bundesland ("" = keins, "auto" = Standort). */
    fun setting(c: Context) = Settings.prefs(c).getString("traffic_state", "") ?: ""
    fun setSetting(c: Context, v: String) = Settings.prefs(c).edit().putString("traffic_state", v).remove("traffic_loc").apply()

    fun hasPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Aktuelles Bundesland (Kürzel) oder "" = unbekannt (dann gibt es keine Verkehrsmeldungen). */
    fun state(c: Context): String {
        val s = setting(c)
        if (s != "auto") return s
        val p = Settings.prefs(c)
        val cached = p.getString("traffic_loc", "").orEmpty()
        if (cached.contains("|") && System.currentTimeMillis() - cached.substringBefore("|").toLong() < 6 * 3600_000L)
            return cached.substringAfter("|")
        if (!hasPermission(c)) return ""
        return stateByLocation(c) ?: cached.substringAfter("|", "")
    }

    /** Grober letzter Standort (nur auf dem Handy) oder null. */
    fun location(c: Context): android.location.Location? {
        if (!hasPermission(c)) return null
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return runCatching {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        }.getOrNull()
    }

    /** Frischer grober Standort (bis 4 s warten), sonst der letzte bekannte. Nur auf dem Handy. */
    suspend fun freshLocation(c: Context): android.location.Location? {
        if (!hasPermission(c) || android.os.Build.VERSION.SDK_INT < 30) return location(c)
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return location(c)
        val fresh = kotlinx.coroutines.withTimeoutOrNull(4_000) {
            kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { k ->
                val cancel = android.os.CancellationSignal()
                k.invokeOnCancellation { cancel.cancel() }
                runCatching {
                    lm.getCurrentLocation(LocationManager.NETWORK_PROVIDER, cancel, c.mainExecutor) { l -> if (k.isActive) k.resume(l) {} }
                }.onFailure { if (k.isActive) k.resume(null) {} }
            }
        }
        return fresh ?: location(c)
    }

    private fun stateByLocation(c: Context, known: android.location.Location? = null): String? {
        val loc = known ?: location(c) ?: return null
        val key = states.minByOrNull { (_, _, m) ->
            val dy = loc.latitude - m.first; val dx = (loc.longitude - m.second) * 0.65
            dy * dy + dx * dx
        }?.first ?: return null
        Settings.prefs(c).edit().putString("traffic_loc", "${System.currentTimeMillis()}|$key").apply()   // nur lokal gespeichert
        return key
    }

    /** Für "Verkehr jetzt": Standort hat Vorrang (auch wenn "Verkehr im Auto" aus ist), sonst eingestelltes Bundesland. */
    fun stateNow(c: Context, loc: android.location.Location? = null): String = stateByLocation(c, loc) ?: setting(c).takeIf { it != "auto" }.orEmpty().ifEmpty { state(c) }

    fun label(c: Context): String = when (val s = setting(c)) {
        "" -> "Aus"
        "auto" -> state(c).let { if (it.isEmpty()) "Standort (noch unbekannt)" else "Standort: " + nameOf(it) }
        else -> nameOf(s)
    }

    /** Meldet dieser Sender Verkehr für meine Region? */
    fun relevant(c: Context, stationName: String?): Boolean {
        val s = state(c)
        return s.isNotEmpty() && s in regionsOf(stationName)
    }
}
