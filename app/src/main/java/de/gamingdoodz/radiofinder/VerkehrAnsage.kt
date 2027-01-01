package de.gamingdoodz.radiofinder

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * "Verkehr jetzt": Autobahn-Meldungen (Autobahn GmbH, verkehr.autobahn.de) aus der Nähe holen und per Sprachausgabe vorlesen.
 * Nur auf Tipp, direkt vom Handy (kein Hitradar-Server). Musik wird nur leiser (Audiofokus) und läuft danach weiter.
 */
object VerkehrAnsage {
    private const val BASE = "https://verkehr.autobahn.de/o/autobahn/"
    private const val NEAR_KM = 80.0

    private val roads = mapOf(
        "BW" to "A5 A6 A7 A8 A81 A96 A98 A656", "BY" to "A3 A6 A7 A8 A9 A70 A71 A72 A73 A92 A93 A94 A95 A96 A99",
        "BE" to "A10 A100 A111 A113 A115", "BB" to "A9 A10 A11 A12 A13 A15 A19 A24", "HB" to "A1 A27 A281",
        "HH" to "A1 A7 A23 A24 A25 A255", "HE" to "A3 A5 A7 A44 A45 A48 A49 A60 A66 A67 A661",
        "MV" to "A14 A19 A20 A24", "NI" to "A1 A2 A7 A27 A28 A29 A30 A31 A37 A39 A352",
        "NW" to "A1 A2 A3 A4 A30 A31 A33 A40 A42 A43 A44 A45 A46 A52 A57 A59 A61 A67",
        "RP" to "A1 A3 A6 A8 A48 A60 A61 A62 A63 A65", "SL" to "A1 A6 A8 A620 A623",
        "SN" to "A4 A9 A13 A14 A17 A38 A72", "ST" to "A2 A9 A14 A36 A38 A71 A143", "SH" to "A1 A7 A20 A21 A23 A24 A25",
        "TH" to "A4 A9 A38 A71 A73",
    )

    private var tts: TextToSpeech? = null
    private var focus: AudioFocusRequest? = null

    private class Meldung(val text: String, val km: Double, val blocked: Boolean, val raw: String = "")

    /** Diagnose-Text (kein genauer Standort): Bundesland, Quelle des Orts, Straßen, Anzahl Meldungen (null = Fehler), Dauer. */
    fun diagText(state: String, withLoc: Boolean, roadCount: Int, count: Int?, ms: Long) =
        "Verkehr jetzt: Land ${state.ifEmpty { "?" }}, ${if (withLoc) "Standort" else "Einstellung"}, $roadCount Straßen, " +
            (if (count == null) "FEHLER (nicht erreichbar)" else "$count Meldungen") + ", ${ms / 1000.0} s"

    private fun diag(c: Context, text: String) {
        runCatching {
            val line = java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(java.util.Date()) + " | NOTIZ | " + text
            val p = HitMix.prefs(c)
            val old = p.getString("switchlog", "")!!.split("\n").filter { it.isNotBlank() }
            p.edit().putString("switchlog", (listOf(line) + old).take(1500).joinToString("\n")).apply()
            TestLog.add(c, "WECHSEL $line")
        }
    }

    /** Holt und liest vor. Gibt eine kurze Meldung für die Anzeige zurück. */
    suspend fun sprich(c: Context): String {
        val loc = Verkehr.freshLocation(c)
        val state = Verkehr.stateNow(c, loc)
        val list = roads[state]?.split(" ")
        if (list == null) { diag(c, diagText(state, loc != null, 0, 0, 0)); return "Für diese Region gibt es keine Autobahn-Meldungen" }
        val t0 = System.currentTimeMillis()
        val found = withContext(Dispatchers.IO) { holen(list, loc) }
        diag(c, diagText(state, loc != null, list.size, found?.size, System.currentTimeMillis() - t0))
        found?.forEach {
            diag(c, "Verkehr gelesen (${it.km.toInt()} km): \"${it.text}\"".take(500))
            diag(c, "Verkehr ROH: ${it.raw}".take(1200))
        }
        if (found == null) return "Verkehr gerade nicht erreichbar"
        val texts = if (found.isEmpty()) listOf("Keine Staus oder Sperrungen auf den Autobahnen in deiner Nähe.")
            else listOf("Meldungen der Autobahn GmbH in deiner Nähe.") + found.map { it.text }
        withContext(Dispatchers.Main) { lesen(c.applicationContext, texts) }
        return if (found.isEmpty()) "Keine Staus bei dir" else "${found.size} Meldungen"
    }

    private suspend fun holen(list: List<String>, loc: android.location.Location?): List<Meldung>? = coroutineScope {
        // Verkehrsmeldungen und Sperrungen je Autobahn (Baustellen nicht: meist Dauerbaustellen)
        val arten = listOf("warning" to "", "closure" to "Sperrung")
        val res = list.flatMap { r -> arten.map { (typ, art) -> async { Triple(typ, art, Net.get("$BASE$r/services/$typ", connectMs = 6000, readMs = 8000, maxBytes = 500_000)) } } }.awaitAll()
        if (res.all { it.third == null }) return@coroutineScope null
        res.flatMap { (typ, art, body) ->
            if (body == null) emptyList() else runCatching {
                val arr = JSONObject(body).optJSONArray(typ) ?: return@runCatching emptyList()
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> meldung(o, loc, art) } }
            }.getOrDefault(emptyList())
        }.sortedWith(compareBy({ !it.blocked }, { it.km })).take(5)
    }

    private fun meldung(o: JSONObject, loc: android.location.Location?, art: String = ""): Meldung? {
        if (o.optBoolean("future", false) || o.optString("future") == "true") return null   // noch nicht gültig
        // Alte Meldungen (Beginn vor über 24 Stunden, nicht gesperrt) sind meist Dauerbaustellen: nicht vorlesen
        val since = runCatching { java.time.OffsetDateTime.parse(o.optString("startTimestamp")).toInstant().toEpochMilli() }.getOrNull()
        if (since != null && System.currentTimeMillis() - since > 24 * 3600_000L && o.optString("isBlocked") != "true") return null
        var km = 0.0
        if (loc != null) {
            val co = o.optJSONObject("coordinate") ?: return null
            val lat = co.optString("lat").toDoubleOrNull() ?: return null
            val lon = co.optString("long").toDoubleOrNull() ?: return null
            val r = FloatArray(1)
            android.location.Location.distanceBetween(loc.latitude, loc.longitude, lat, lon, r)
            km = r[0] / 1000.0
            if (km > NEAR_KM) return null
        }
        val d = o.optJSONArray("description")
        val lines = (0 until (d?.length() ?: 0)).map { d!!.optString(it).trim() }.filter { it.isNotEmpty() }
        val road = o.optString("title").substringBefore("|").trim()
        val artWort = art.ifEmpty { staubArt(o.optString("abnormalTrafficType")) }
        val text = sprechtext(kopf(road, o.optString("subtitle"), artWort), lines, maxZeilen = 4)
        // Rohfelder für die Diagnose (ohne Koordinaten)
        val raw = "title=" + o.optString("title") + " | sub=" + o.optString("subtitle") + " | icon=" + o.optString("icon") +
            " | art=" + art + " | stau=" + o.optString("abnormalTrafficType") + " | verz=" + o.optString("delayTimeValue") + " | km/h=" + o.optString("averageSpeed") + " | typ=" + o.optString("display_type") + " | gesperrt=" + o.optString("isBlocked") + " | seit=" + o.optString("startTimestamp") +
            " | zukunft=" + o.optString("future") + " | footer=" + o.optString("footer") + " | empfehlung=" + o.optString("routeRecommendation")
        return Meldung(text, km, o.optString("isBlocked") == "true", raw + "\nZEILEN " + lines.joinToString(" / "))
    }

    /** Feld abnormalTrafficType der Autobahn-Schnittstelle -> Wort für die Ansage ("" = unbekannt). */
    fun staubArt(t: String): String = when (t.uppercase()) {
        "SLOW_TRAFFIC" -> "Zähfließender Verkehr"
        "QUEUING_TRAFFIC" -> "Stockender Verkehr"
        "STATIONARY_TRAFFIC" -> "Stau"
        "TRAFFIC_BUILDING_UP" -> "Stau bildet sich"
        "TRAFFIC_CONGESTION" -> "Stau"
        else -> ""
    }

    /** "A93" + "Weiden -> Holledau" = "A93 in Richtung Holledau". */
    fun kopf(road: String, sub: String, art: String = ""): String {
        val dest = sub.substringAfter("->", "").trim()
        val k = if (dest.isEmpty()) road else "$road in Richtung $dest"
        return if (art.isEmpty()) k else "$art auf $k"
    }

    /** Titel/Untertitel + Textzeilen zu natürlichen Sätzen: ohne Ereignisnummer, Technikzeilen, Wiederholungen der Straße. */
    fun sprechtext(kopf: String, lines: List<String>, maxZeilen: Int = 4): String {
        val road = Regex("A\\d+").find(kopf)?.value ?: kopf.substringBefore(" ").trim()
        val rest = lines.filterNot { it.startsWith("Ereignisnummer", true) || it.startsWith("Zusammengesetzte", true) }
            .map { it.replace(Regex("^" + Regex.escape(road) + "\\s*:\\s*"), "").replace(Regex("^.*?(in Richtung|->|→)\\s*[^,]+,\\s*(?=zwischen)"), "") }
        return sprechtext(listOf(kopf) + rest, maxZeilen)
    }

    private val zeitStart = Regex("(?i)^(beginn|ende|stand|dauer|gültig|aktualisiert|zeitraum|quelle|von|bis|ab)\\b[^a-zäöü]*\\d")
    private val datum = Regex("\\d{1,2}\\.\\d{1,2}\\.(\\d{2,4})?")
    private val uhr = Regex("\\d{1,2}:\\d{2}(\\s*Uhr)?|\\b\\d{1,2}\\s*Uhr\\b")

    /** Zeile besteht nur aus Zeitangaben (Beginn/Ende/Datum/Uhrzeit): nicht vorlesen. */
    fun zeitZeile(x: String): Boolean = zeitStart.containsMatchIn(x.trim()) || (x.trim().length < 40 && (datum.containsMatchIn(x) || uhr.containsMatchIn(x)) && !x.contains(Regex("(?i)stau|unfall|sperr|gefahr|baustelle|verkehr")))

    /** Datum und Uhrzeit aus einer Zeile entfernen (samt "am", "um", "ab", "bis"). */
    fun ohneZeit(x: String) = x.replace(Regex("(?i)\\b(am|um|ab|bis|seit|von)?\\s*(${datum.pattern})\\s*(${uhr.pattern})?"), " ")
        .replace(Regex("(?i)\\b(um|ab|bis|seit|von)\\s*(${uhr.pattern})"), " ").replace(Regex("\\s+"), " ").trim()

    /** Macht aus Meldungstext natürliche Sätze für die Sprachausgabe (keine Zeichen vorlesen, Abkürzungen ausschreiben). */
    fun sprechtext(parts: List<String>, maxZeilen: Int = 99): String {
        fun clean(x: String) = x
            .replace(Regex("\\s*(<->|<=>|->|=>|→|–>|-->|>>|>)\\s*"), " in Richtung ")
            .replace(Regex("\\s*(<-|<=|←|<<|<)\\s*"), " ")
            .replace(Regex("\\bRi\\.\\s*"), "Richtung ")
            .replace(Regex("\\bAS\\b\\.?"), "Anschlussstelle").replace(Regex("\\bAD\\b"), "Autobahndreieck").replace(Regex("\\bAK\\b"), "Autobahnkreuz")
            .replace(Regex("\\bkm\\b"), "Kilometer").replace(Regex("\\bLKW\\b", RegexOption.IGNORE_CASE), "Lkw")
            .replace(Regex("(?<=\\d)\\s*t\\b"), " Tonnen").replace(Regex("(?<=\\d)\\.(?=\\d)"), ",").replace("&", " und ").replace("+", " plus ").replace("%", " Prozent")
            .replace(Regex("\\b([A-Z])\\s?(\\d{1,3})\\b")) { "${it.groupValues[1]} ${it.groupValues[2]}" }   // A7 -> "A 7" = "A sieben"
            .replace(Regex("\\s+[-–—|/]+\\s+"), ", ").replace(Regex("(?<=\\p{L})[-–—/](?=\\p{L})"), " ")
            .replace(Regex("[\\[\\]()*_#~^=|\\\\\"„“”]"), " ").replace(Regex("\\s+"), " ").trim(' ', ',', '.', ';', ':')
        return parts.filter { !zeitZeile(it) }.map { clean(ohneZeit(it)) }.filter { it.isNotBlank() }.take(maxZeilen)
            .joinToString(". ").take(300).trim(' ', ',', '.') + "."
    }

    @Volatile private var startedAt = 0L
    @Volatile private var speaking = false

    fun isSpeaking() = speaking

    @Volatile private var idx = 0
    @Volatile private var total = 1
    @Volatile private var estMs = 0L

    /** Für die Anzeige: Titel, Untertitel, Fortschritt 0..1000. null = es wird nicht vorgelesen. */
    fun status(): Triple<String, String, Int>? {
        if (!speaking) return null
        val el = System.currentTimeMillis() - startedAt
        val left = ((estMs - el) / 1000).coerceAtLeast(0)
        val sub = (if (total > 1) "Meldung ${idx.coerceAtLeast(1)} von ${total - 1} · " else "") + "noch ca. %d:%02d".format(left / 60, left % 60)
        return Triple("Verkehr in deiner Nähe", sub, (1000 * el / estMs.coerceAtLeast(1)).toInt().coerceIn(0, 1000))
    }

    /** Geschätzte Sprechdauer (~14 Zeichen/s bei Tempo 0,95) plus Pausen. */
    fun estimate(texts: List<String>): Long = texts.sumOf { (it.length * 1000L / 13) } + 700L * (texts.size - 1)

    /** Vorlesen sofort beenden (Pause/Weiter in der App, Benachrichtigung oder Android Auto). Kurz nach dem Start ignoriert. */
    fun stop(c: Context, force: Boolean = false) {
        if (!speaking || (!force && System.currentTimeMillis() - startedAt < 4000)) return
        speaking = false
        tts?.stop()
        focus?.let { (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
    }

    private fun bestVoice(t: TextToSpeech): android.speech.tts.Voice? = runCatching {
        t.voices.orEmpty().filter { it.locale.language == "de" && !it.features.contains("notInstalled") }
            .maxWithOrNull(compareBy<android.speech.tts.Voice>({ it.locale.country == "DE" }, { it.quality }, { -it.latency }))
    }.getOrNull()

    private fun lesen(c: Context, texts: List<String>) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val say = { t: TextToSpeech ->
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            focus = req
            am.requestAudioFocus(req)
            t.setAudioAttributes(attrs)
            t.setSpeechRate(0.95f)
            bestVoice(t)?.let { t.voice = it }
            val last = "verkehr${texts.size - 1}"
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { id?.removePrefix("verkehr")?.toIntOrNull()?.let { idx = it } }
                override fun onDone(id: String?) { if (id == last) { speaking = false; focus?.let { am.abandonAudioFocusRequest(it) } } }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { speaking = false; focus?.let { am.abandonAudioFocusRequest(it) } }
            })
            startedAt = System.currentTimeMillis(); speaking = true; idx = 0; total = texts.size; estMs = estimate(texts)
            t.stop()
            texts.forEachIndexed { i, x ->
                t.speak(x, TextToSpeech.QUEUE_ADD, null, "verkehr$i")
                if (i < texts.size - 1) t.playSilentUtterance(700, TextToSpeech.QUEUE_ADD, "pause$i")
            }
        }
        tts?.let { say(it); return }
        tts = TextToSpeech(c) { st ->
            val t = tts
            if (st == TextToSpeech.SUCCESS && t != null) { t.language = Locale.GERMANY; say(t) } else tts = null
        }
    }
}
