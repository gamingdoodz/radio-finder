package de.gamingdoodz.radiofinder

import android.content.Context
import android.content.SharedPreferences

object Settings {
    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Datensparen unterwegs: mobil nur die beliebtesten Sender durchsuchen. */
    fun saver(context: Context) = prefs(context).getBoolean("saver", true)
    fun setSaver(context: Context, on: Boolean) = prefs(context).edit().putBoolean("saver", on).apply()

    /** Ende des Schlaf-Timers (0 = aus). */
    fun sleepEnd(context: Context) = prefs(context).getLong("sleepEnd", 0L)
    fun setSleepEnd(context: Context, end: Long) = prefs(context).edit().putLong("sleepEnd", end).apply()

    /** Audioqualität: 0 = Datensparend, 1 = Normal, 2 = Hoch. */
    /** 0 Sparend, 1 Normal, 2 Hoch, 3 Automatisch (WLAN hoch, mobil normal). */
    /** Design: 0 wie das Handy, 1 hell, 2 dunkel. */
    fun theme(context: Context) = prefs(context).getInt("theme", 0)
    fun setTheme(context: Context, v: Int) = prefs(context).edit().putInt("theme", v).apply()

    /** Schriftgröße: 0 klein, 1 normal, 2 groß, 3 sehr groß. */
    fun textSize(context: Context) = prefs(context).getInt("textsize", 1)
    fun setTextSize(context: Context, v: Int) = prefs(context).edit().putInt("textsize", v).apply()
    fun textScale(context: Context) = listOf(0.9f, 1f, 1.15f, 1.3f)[textSize(context).coerceIn(0, 3)]

    /** Kompakte Ansicht: kleinere Karten, mehr auf einen Blick. */
    fun compact(context: Context) = prefs(context).getBoolean("compact", false)
    fun setCompact(context: Context, v: Boolean) = prefs(context).edit().putBoolean("compact", v).apply()

    /** Startseite: welche Bereiche angezeigt werden. */
    val homeSections = listOf("again" to "Zuletzt gestartet",
        "live" to "Jetzt im Radio", "playlists" to "Playlists für dich")
    fun homeOn(context: Context, key: String) = prefs(context).getBoolean("home_$key", key != "again")
    fun setHomeOn(context: Context, key: String, v: Boolean) = prefs(context).edit().putBoolean("home_$key", v).apply()

    /** Mit welchem Reiter die App startet: 0 Start, 1 Musik, 2 Hörspiele, 3 Bibliothek. */
    fun startTab(context: Context) = prefs(context).getInt("starttab", 0)
    fun setStartTab(context: Context, v: Int) = prefs(context).edit().putInt("starttab", v).apply()

    /** Anonym beitragen (welche Lieder beliebt sind), Standard: an. */
    fun share(context: Context) = prefs(context).getBoolean("share", true)
    fun setShare(context: Context, v: Boolean) = prefs(context).edit().putBoolean("share", v).apply()

    /** Wächter: bei Fund sofort umschalten (sonst nur Benachrichtigung mit "Jetzt hören"). */
    fun watchAuto(context: Context) = prefs(context).getBoolean("watch_auto", false)
    fun setWatchAuto(context: Context, on: Boolean) = prefs(context).edit().putBoolean("watch_auto", on).apply()

    /** Werbung am Senderanfang stumm schalten (mit Countdown). */
    fun muteAds(context: Context) = prefs(context).getBoolean("mute_ads", true)
    fun soundSense(context: Context) = prefs(context).getBoolean("sound_sense", true)
    fun setSoundSense(context: Context, on: Boolean) = prefs(context).edit().putBoolean("sound_sense", on).apply()
    fun setMuteAds(context: Context, on: Boolean) = prefs(context).edit().putBoolean("mute_ads", on).apply()

    /** Aus welchen Ländern Sender genommen werden (gegen fremdsprachige Werbung). */
    fun region(context: Context) = prefs(context).getString("region", "dach") ?: "dach"
    fun homeCountries(context: Context) = (prefs(context).getString("homeCountry", "") ?: "").split(',').filter { it.length == 2 }
    fun setHomeCountries(context: Context, l: List<String>) = prefs(context).edit().putString("homeCountry", l.joinToString(",")).apply()
    fun setRegion(context: Context, r: String) = prefs(context).edit().putString("region", r).apply()

    /** Mix-Regeln (Standard = bisheriges Verhalten): Sprach-Empfindlichkeit 0–4, Schonfrist am Senderanfang in s, Sperrdauer in Min. */
    val talkNames = listOf("Sehr gelassen", "Gelassen", "Normal", "Streng", "Sehr streng")
    /** Automatisch (Vorgabe): die empfohlenen Werte kommen aus schalter.json (aus Diagnosen ermittelt), sonst die Standardwerte. */
    fun ruleAuto(context: Context) = prefs(context).getBoolean("r_auto", true)
    fun ruleTalk(context: Context) = if (ruleAuto(context)) Schalter.regel("talk", 2, 0, 4) else prefs(context).getInt("r_talk", 2).coerceIn(0, 4)
    fun ruleGrace(context: Context) = if (ruleAuto(context)) Schalter.regel("grace", 8, 0, 20) else prefs(context).getInt("r_grace", 8).coerceIn(0, 20)
    fun ruleBan(context: Context) = if (ruleAuto(context)) Schalter.regel("ban", 5, 1, 10) else prefs(context).getInt("r_ban", 5).coerceIn(1, 10)
    fun ruleLive(context: Context) = if (ruleAuto(context)) Schalter.regel("liveleft", 90, 30, 180) else prefs(context).getInt("r_live", 90).coerceIn(30, 180)
    /** Beim Wegwischen der App stoppen: Standard aus (Wiedergabe läuft weiter). */
    fun stopOnClose(context: Context) = prefs(context).getBoolean("stop_on_close", false)
    fun setStopOnClose(context: Context, on: Boolean) = prefs(context).edit().putBoolean("stop_on_close", on).apply()
    /** Sprache im Hit-Mix überspringen (Moderation, Nachrichten, Jingles): Standard an. Aus: Sprache bleibt hörbar. */
    fun skipTalk(context: Context) = prefs(context).getBoolean("skip_talk", true)
    fun setSkipTalk(context: Context, on: Boolean) = prefs(context).edit().putBoolean("skip_talk", on).apply()
    fun setRuleAuto(context: Context, on: Boolean) { prefs(context).edit().putBoolean("r_auto", on).apply(); LiveIndex.cardMarginMs = ruleLive(context) * 1000L }
    fun setRule(context: Context, key: String, v: Int) { prefs(context).edit().putInt(key, v).apply(); LiveIndex.cardMarginMs = ruleLive(context) * 1000L }
    /** Wie lange Sprache am Stück gehört werden muss, bevor sie zählt (Faktor je Stufe). */
    fun talkMsFor(level: Int, ms: Long): Long = (ms * listOf(1.6, 1.25, 1.0, 0.8, 0.65)[level.coerceIn(0, 4)]).toLong()
    fun talkMs(context: Context, ms: Long): Long = talkMsFor(ruleTalk(context), ms)
    fun rulesText(context: Context) = "Regler (${if (ruleAuto(context)) "automatisch" else "von Hand"}): Sprache ${talkNames[ruleTalk(context)]}, Schonfrist ${ruleGrace(context)} s, Sperre ${ruleBan(context)} Min, Live-Karten ab ${ruleLive(context)} s Rest, Sprache überspringen ${if (skipTalk(context)) "an" else "aus"}"

    private fun bytes(c: Context) = android.os.Process.myUid().let { android.net.TrafficStats.getUidRxBytes(it) + android.net.TrafficStats.getUidTxBytes(it) }
    private fun battery(c: Context) = (c.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /** Messung für die Diagnose beginnen (App-Start, wenn noch keine läuft; nach dem Senden neu). */
    fun usageStart(context: Context, force: Boolean = false) {
        val p = prefs(context)
        if (!force && p.contains("use_t0")) return
        p.edit().putLong("use_t0", System.currentTimeMillis()).putLong("use_b0", bytes(context)).putInt("use_bat0", battery(context)).apply()
    }

    /** Diagnose-Zeile: Dauer, Daten (MB, App insgesamt), Akku seit Messbeginn, dazu die Einstellungen, die den Verbrauch bestimmen. */
    fun usageText(context: Context): String = runCatching {
        val p = prefs(context)
        val t0 = p.getLong("use_t0", 0L)
        val min = if (t0 > 0) (System.currentTimeMillis() - t0) / 60_000L else 0L
        val mb = (bytes(context) - p.getLong("use_b0", 0L)).takeIf { it >= 0 }?.let { "${it / 1_048_576L} MB" } ?: "?"
        val bat = battery(context)
        val ch = if ((context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager).isCharging) ", lädt" else ""
        "Verbrauch seit $min Min: Daten $mb (alle Netze), Akku ${p.getInt("use_bat0", bat)} % → $bat %$ch | Datensparen ${if (saver(context)) "an" else "aus"}, Qualität ${listOf("sparsam", "normal", "hoch", "automatisch").getOrElse(quality(context)) { "?" }} (gerade ${if (highQuality(context)) "hoch" else "sparsam"}), Netz ${if (Net.isUnmetered(context)) "WLAN" else "mobil"}"
    }.getOrDefault("Verbrauch: ?")

    fun quality(context: Context) = prefs(context).getInt("quality", 3)

    /** Gerade hohe Qualität? Bei "Automatisch" je nach WLAN oder mobilen Daten. */
    fun highQuality(context: Context): Boolean = when (quality(context)) {
        2 -> true
        3 -> Net.isUnmetered(context)
        else -> false
    }
    fun setQuality(context: Context, q: Int) = prefs(context).edit().putInt("quality", q).apply()

    /** Lautstärke zwischen Sendern angleichen. */
    fun klang(context: Context) = prefs(context).getString("klang", "auto") ?: "auto"
    fun setKlang(context: Context, v: String) = prefs(context).edit().putString("klang", v).apply()
    fun normalize(context: Context) = prefs(context).getBoolean("normalize", true)
    fun setNormalize(context: Context, on: Boolean) = prefs(context).edit().putBoolean("normalize", on).apply()

    /** Kinder-Modus mit PIN. */
    fun kidsMode(context: Context) = prefs(context).getBoolean("kidsMode", false)
    fun setKidsMode(context: Context, on: Boolean) = prefs(context).edit().putBoolean("kidsMode", on).apply()
    fun pin(context: Context) = prefs(context).getString("pin", "") ?: ""
    fun setPin(context: Context, pin: String) = prefs(context).edit().putString("pin", pin).apply()

    // Radio-Wecker
    fun alarmOn(context: Context) = prefs(context).getBoolean("alarmOn", false)
    fun alarmHour(context: Context) = prefs(context).getInt("alarmH", 6)
    fun alarmMinute(context: Context) = prefs(context).getInt("alarmM", 30)
    fun alarmWeekdays(context: Context) = prefs(context).getBoolean("alarmWeekdays", true)
    /** "hitmix:<genre>" oder ein gespeicherter Eintrag als JSON. */
    fun alarmSource(context: Context) = prefs(context).getString("alarmSource", "hitmix:pop") ?: "hitmix:pop"
    fun alarmLabel(context: Context) = prefs(context).getString("alarmLabel", "Guten-Morgen-Mix") ?: "Guten-Morgen-Mix"

    fun setAlarm(
        context: Context,
        on: Boolean = alarmOn(context),
        hour: Int = alarmHour(context),
        minute: Int = alarmMinute(context),
        weekdays: Boolean = alarmWeekdays(context),
        source: String = alarmSource(context),
        label: String = alarmLabel(context),
    ) {
        prefs(context).edit()
            .putBoolean("alarmOn", on).putInt("alarmH", hour).putInt("alarmM", minute)
            .putBoolean("alarmWeekdays", weekdays).putString("alarmSource", source).putString("alarmLabel", label)
            .apply()
        AlarmScheduler.schedule(context)
    }
}
