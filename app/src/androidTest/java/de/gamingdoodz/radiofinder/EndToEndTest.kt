package de.gamingdoodz.radiofinder

import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream

/**
 * Echter Durchlauf auf einem Emulator: Hit-Mix starten, weiter/zurück drücken, Netz wegnehmen.
 * Gemessen wird nur (Werte ins Log), nichts wird gespeichert: pro Sekunde Sender, Titel, Klang-Erkennung, Lautstärke.
 */
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tag = "E2E"
    private class Tick(val t: Long, val label: String, val station: String?, val title: String?, val state: SoundSense.State, val vol: Float, val playing: Boolean)
    private val ticks = ArrayList<Tick>()
    private lateinit var c: MediaController
    private var t0 = 0L
    private var lastTitle: String? = null
    private var lastStation: String? = null
    private var balkenFehler = 0
    private var scenario: ActivityScenario<MainActivity>? = null

    private fun sh(cmd: String) {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
    }

    private fun cmd(action: String, args: Bundle = Bundle.EMPTY) {
        var f: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult>? = null
        inst.runOnMainSync { f = c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
        if (action == "NEXT_HIT" || action == "PREV_HIT") {
            val code = try { f!!.get(30, java.util.concurrent.TimeUnit.SECONDS).resultCode } catch (e: Exception) { -999 }
            Log.i(tag, "CMD $action -> Ergebnis $code (0 = ok) | ${HitMix.prefs(inst.targetContext).getString("now", "")}")
        }
    }

    private fun sample(label: String) {
        var vol = 1f; var playing = false
        inst.runOnMainSync { vol = c.volume; playing = c.isPlaying }
        val t = Tick((System.currentTimeMillis() - t0) / 1000, label, NowSong.stationId, NowSong.title, SoundSense.state, vol, playing)
        ticks.add(t)
        if (t.title != lastTitle && t.title != null && lastTitle != null && t.station == lastStation) {
            val now = System.currentTimeMillis()
            val diff = if (NowSong.startMs > 0) (now - NowSong.startMs) / 1000 else -1
            Log.i(tag, "TITELWECHSEL ${t.t}s: Lied-Anfang laut App vor $diff s (selbst gehört=${NowSong.startLocal}, ±${NowSong.startAccMs / 1000} s, Länge ${NowSong.durMs / 1000} s) -> ${t.title}")
            if (NowSong.startLocal && diff > 4) { balkenFehler++; Log.i(tag, "BALKEN-FEHLER: selbst gehörter Anfang liegt $diff s zurück, sollte ~0 sein") }
        }
        lastTitle = t.title; lastStation = t.station
        Log.i(tag, "tick ${t.t}s [$label] st=${t.station?.take(8)} title=${t.title} sound=${t.state} vol=${t.vol} play=${t.playing}")
    }

    private fun watch(sec: Int, label: String, every: Int = 1, onEvery: (() -> Unit)? = null) {
        for (i in 0 until sec) {
            sample(label)
            if (onEvery != null && i % every == 0) onEvery()
            Thread.sleep(1000)
        }
    }

    private fun setup() {
        sh("pm grant ${inst.targetContext.packageName} android.permission.POST_NOTIFICATIONS")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(3000)
        val token = SessionToken(inst.targetContext, ComponentName(inst.targetContext, PlaybackService::class.java))
        var fut: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
        inst.runOnMainSync { fut = MediaController.Builder(inst.targetContext, token).buildAsync() }
        c = fut!!.get()
        t0 = System.currentTimeMillis()
    }

    /** Sender suchen (radio-browser) und gezielt anhören: wie viel Sprache/Werbung kommt durch? */
    @Test fun sender() {
        setup()
        val names = listOf("Antenne Thüringen", "Ella Christmas", "NDR 2")
        for (n in names) {
            val st = findStation(n)
            if (st == null) { Log.i(tag, "Sender nicht gefunden: $n"); continue }
            Log.i(tag, "== Sender $n -> ${st.name}")
            inst.runOnMainSync { c.setMediaItem(st.toEntry(null).toMediaItem()); c.prepare(); c.play() }
            watch(420, n)
        }
        summary()
    }

    private fun findStation(name: String): Station? = try {
        val q = java.net.URLEncoder.encode(name, "UTF-8")
        val txt = java.net.URL("https://de1.api.radio-browser.info/json/stations/search?name=$q&limit=5&order=votes&reverse=true&hidebroken=true").readText()
        val a = org.json.JSONArray(txt)
        val o = (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("url_resolved").startsWith("http") }
        o?.let { Station(it.optString("stationuuid"), it.optString("name"), it.optString("url_resolved"), "", false) }
    } catch (e: Exception) { Log.i(tag, "Suche fehlgeschlagen: $e"); null }

    @Test fun durchlauf() {
        setup()

        Log.i(tag, "== Phase 1: Rock-Mix 5 Min. ruhig hören")
        cmd("HITMIX", Bundle().apply { putString("genre", "rock") })
        watch(300, "ruhig")

        Log.i(tag, "== Phase 2: 20x Weiter (alle 4 s), 5x Zurück")
        watch(80, "weiter", 4) { cmd("NEXT_HIT") }
        watch(20, "zurueck", 4) { cmd("PREV_HIT") }

        Log.i(tag, "== Phase 3: schnelles Tippen, 12x Weiter im 0,7-s-Takt")
        for (i in 0 until 12) { cmd("NEXT_HIT"); sample("schnell"); Thread.sleep(700) }
        watch(30, "nach-schnell")

        Log.i(tag, "== Phase 4: Netz weg 25 s")
        sh("svc wifi disable"); sh("svc data disable")
        watch(25, "netz-weg")
        sh("svc wifi enable"); sh("svc data enable")
        watch(60, "netz-zurueck")
        cmd("NEXT_HIT")
        watch(30, "nach-netz")

        Log.i(tag, "== Phase 5: Charts-Mix 4 Min.")
        cmd("HITMIX", Bundle().apply { putString("genre", "") })
        watch(240, "charts")

        cmd("HITMIX", Bundle().apply { putBoolean("stop", true) })
        dumpSwitchLog()
        summary()
    }

    private fun dumpSwitchLog() {
        HitMix.prefs(inst.targetContext).getString("switchlog", "")!!.split("\n").filter { it.isNotBlank() }.reversed()
            .forEach { Log.i(tag, "SWITCH $it") }
    }

    private fun device() = androidx.test.uiautomator.UiDevice.getInstance(inst)
    private fun tapText(t: String, contains: Boolean = false): Boolean {
        val o = device().findObject(if (contains) androidx.test.uiautomator.By.textContains(t) else androidx.test.uiautomator.By.text(t))
        return if (o != null) { o.click(); true } else { Log.i(tag, "UI: nicht gefunden: $t"); false }
    }
    private fun tapDesc(d: String): Boolean {
        val o = device().findObject(androidx.test.uiautomator.By.desc(d))
        return if (o != null) { o.click(); true } else { Log.i(tag, "UI: nicht gefunden (desc): $d"); false }
    }

    /** Wie ein echter Nutzer: Live-Karte antippen, Weiter, Hit-Mix-Kachel, Weiter, Suche. */
    @Test fun nutzer() { try { nutzerBody() } catch (e: Throwable) { Log.i(tag, "TESTFEHLER nutzer: $e"); try { summary() } catch (_: Throwable) {} } }
    private fun nutzerBody() {
        setup()
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
        if (device().findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { device().pressBack(); Thread.sleep(1500) }
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 60_000)
        Log.i(tag, "== UI 1: Live-Karte antippen")
        tapText("LIVE", contains = true)
        Thread.sleep(8000)
        val texts = device().findObjects(androidx.test.uiautomator.By.pkg(inst.targetContext.packageName)).mapNotNull { it.text }.filter { it.isNotBlank() }.distinct().take(25)
        Log.i(tag, "UI: sichtbare Texte nach Tippen: $texts")
        watch(45, "live-karte")
        Log.i(tag, "== UI 2: 6x Weiter (Knopf im Player)")
        watch(48, "weiter-ui", 8) { tapDesc("Weiter") }
        Log.i(tag, "== UI 3: Hit-Mix-Kachel")
        tapText("Hit-Mix")
        watch(60, "mix-start")
        Log.i(tag, "== UI 4: 10x Weiter im Mix")
        watch(70, "mix-weiter", 7) { tapDesc("Weiter") }
        Log.i(tag, "== UI 5: Suche eminem")
        tapText("Lied, Künstler oder Sender")
        Thread.sleep(1000)
        device().executeShellCommand("input text eminem")
        device().pressEnter()
        watch(25, "suche")
        val live = device().findObjects(androidx.test.uiautomator.By.textContains("LIVE")).size
        Log.i(tag, "UI: Live-Treffer sichtbar: $live")
        watch(30, "danach")
        dumpSwitchLog()
        summary()
    }

    /** Lange Hit-Mix-Läufe: Titelwechsel/Balken prüfen, regelmäßig schnell hintereinander Weiter. */
    @Test fun dauer() = dauerLauf(4)

    /** Eine Stunde am Stück (Betreiber-Wunsch): 13 Runden zu je ca. 4,5 Min. */
    @Test fun stunde() = dauerLauf(13)

    /** Über Nacht (Betreiber-Wunsch): 60 Runden, gut 4 Stunden am Stück. */
    @Test fun nacht() = dauerLauf(60)

    private fun dauerLauf(rounds: Int) {
        setup()
        cmd("HITMIX", Bundle().apply { putString("genre", "") })
        for (round in 1..rounds) {
            Log.i(tag, "== Dauer Runde $round: 4 Min. hören")
            watch(240, "dauer$round")
            Log.i(tag, "== Dauer Runde $round: 8x Weiter im 0,8-s-Takt")
            for (i in 0 until 8) { cmd("NEXT_HIT"); sample("klopfen$round"); Thread.sleep(800) }
            for (i in 0 until 3) { cmd("PREV_HIT"); sample("klopfen$round"); Thread.sleep(800) }
        }
        cmd("HITMIX", Bundle().apply { putBoolean("stop", true) })
        Log.i(tag, "BALKEN-FEHLER gesamt: $balkenFehler")
        dumpSwitchLog()
        summary()
    }

    /**
     * Android Auto wie ein Auto-Gerät: über den Media-Browser (so fragt Android Auto die App) Ordner durchblättern,
     * Hit-Mix aus der Liste starten, Weiter drücken. Das echte Auto-Display (Desktop Head Unit) und Chromecast gehen im Emulator nicht.
     */
    @Test fun auto() { try { autoBody() } catch (e: Throwable) { Log.i(tag, "TESTFEHLER auto: $e"); try { summary() } catch (_: Throwable) {} } }
    private fun autoBody() {
        ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(3000)
        val token = SessionToken(inst.targetContext, ComponentName(inst.targetContext, PlaybackService::class.java))
        var fut: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaBrowser>? = null
        inst.runOnMainSync { fut = androidx.media3.session.MediaBrowser.Builder(inst.targetContext, token).buildAsync() }
        val b = fut!!.get(30, java.util.concurrent.TimeUnit.SECONDS)
        fun <T> main(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; return r!! }
        val root = main { b.getLibraryRoot(null) }.get(30, java.util.concurrent.TimeUnit.SECONDS)
        Log.i(tag, "AUTO Wurzel: code=${root.resultCode} ${root.value?.mediaMetadata?.title}")
        val top = main { b.getChildren(root.value!!.mediaId, 0, 50, null) }.get(30, java.util.concurrent.TimeUnit.SECONDS).value ?: emptyList()
        Log.i(tag, "AUTO Reiter (${top.size}): " + top.joinToString { it.mediaMetadata.title.toString() })
        var firstPlayable: androidx.media3.common.MediaItem? = null
        for (f in top) {
            val r = try { main { b.getChildren(f.mediaId, 0, 50, null) }.get(30, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { Log.i(tag, "AUTO-FEHLER ${f.mediaMetadata.title}: $e"); continue }
            val list = r.value ?: emptyList()
            val bad = list.count { it.mediaMetadata.title.isNullOrBlank() }
            Log.i(tag, "AUTO Ordner ${f.mediaMetadata.title}: code=${r.resultCode} ${list.size} Einträge, ohne Titel=$bad: " + list.take(6).joinToString { it.mediaMetadata.title.toString() })
            if (firstPlayable == null && f.mediaMetadata.title.toString().contains("Musik")) firstPlayable = list.firstOrNull { it.mediaMetadata.isPlayable == true }
            if (list.isEmpty()) Log.i(tag, "AUTO-FEHLER leerer Ordner ${f.mediaMetadata.title}")
        }
        val item = firstPlayable ?: run { Log.i(tag, "AUTO-FEHLER kein abspielbarer Eintrag in Für dich"); b.release(); return }
        Log.i(tag, "AUTO starte: ${item.mediaMetadata.title}")
        inst.runOnMainSync { b.setMediaItem(item); b.prepare(); b.play() }
        c = b
        t0 = System.currentTimeMillis()
        watch(60, "auto")
        for (i in 0 until 3) { cmd("NEXT_HIT"); watch(25, "auto-weiter") }
        val found = main { b.search("Queen", null) }
        Log.i(tag, "AUTO Suche: code=${try { found.get(20, java.util.concurrent.TimeUnit.SECONDS).resultCode } catch (e: Exception) { e.toString() }}")
        summary()
    }

    /** Genre-Treue: Mixe 4 Min. hören, alle gespielten Titel+Sender je Mix auflisten (Zeile GENRE), zum Beurteilen. */
    @Test fun genre() { try { genreBody() } catch (e: Throwable) { Log.i(tag, "TESTFEHLER genre: $e"); try { summary() } catch (_: Throwable) {} } }
    private fun genreBody() {
        setup()
        for (g in listOf("classic", "country", "latin", "jazz", "chill", "schlager", "oldies", "deutschrap", "80s", "rock")) {
            val before = ticks.size
            cmd("HITMIX", Bundle().apply { putString("genre", g) })
            watch(240, "genre $g")
            val l = ticks.drop(before)
            val songs = l.mapNotNull { t -> t.title?.let { "${it.take(60)} @${t.station?.take(6)}" } }.distinct()
            Log.i(tag, "GENRE $g: ${songs.size} Titel: " + songs.joinToString(" | "))
        }
        summary()
    }

    /** Alle Mixe aus dem Auto-Browser (alle Ordner, 2 Ebenen) nacheinander starten, je 40 s hören; Zeile MIXE je Mix. */
    @Test fun mixe() { try { mixeBody() } catch (e: Throwable) { Log.i(tag, "TESTFEHLER mixe: $e"); try { summary() } catch (_: Throwable) {} } }
    private fun mixeBody() {
        ActivityScenario.launch(MainActivity::class.java)
        Thread.sleep(3000)
        val token = SessionToken(inst.targetContext, ComponentName(inst.targetContext, PlaybackService::class.java))
        var fut: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaBrowser>? = null
        inst.runOnMainSync { fut = androidx.media3.session.MediaBrowser.Builder(inst.targetContext, token).buildAsync() }
        val b = fut!!.get(30, java.util.concurrent.TimeUnit.SECONDS)
        fun <T> main(f: () -> T): T { var r: T? = null; inst.runOnMainSync { r = f() }; return r!! }
        fun kids(id: String) = try { main { b.getChildren(id, 0, 100, null) }.get(30, java.util.concurrent.TimeUnit.SECONDS).value ?: emptyList() } catch (e: Exception) { Log.i(tag, "MIXE-FEHLER Ordner $id: $e"); emptyList() }
        val root = main { b.getLibraryRoot(null) }.get(30, java.util.concurrent.TimeUnit.SECONDS).value!!
        val mixes = LinkedHashMap<String, androidx.media3.common.MediaItem>()
        fun walk(id: String, depth: Int) {
            for (it in kids(id)) {
                if (it.mediaMetadata.isPlayable == true && it.mediaId.startsWith("hitmix:")) mixes.putIfAbsent(it.mediaId, it)
                else if (it.mediaMetadata.isBrowsable == true && depth < 2) walk(it.mediaId, depth + 1)
            }
        }
        walk(root.mediaId, 0)
        Log.i(tag, "MIXE gefunden: ${mixes.size}: " + mixes.values.joinToString { it.mediaMetadata.title.toString() })
        c = b
        t0 = System.currentTimeMillis()
        for ((id, item) in mixes.entries.take(40)) {
            val name = item.mediaMetadata.title.toString()
            val before = ticks.size
            inst.runOnMainSync { b.setMediaItem(item); b.prepare(); b.play() }
            watch(40, "mix $name")
            val l = ticks.drop(before)
            val playing = l.count { it.playing }
            val talk = l.count { it.playing && it.state == SoundSense.State.TALK && it.vol > 0.01f }
            val bad = l.count { it.vol > 0.01f && it.title != null && !MixLogic.isMusicTitle(it.title!!) }
            Log.i(tag, "MIXE ${if (playing < 25 || talk > 8) "FEHLER" else "ok"} $name ($id): spielt $playing/40 s, Sprache hoerbar $talk s, Nicht-Lied-Titel $bad s, Sender ${l.mapNotNull { it.station }.distinct().size}, Titel z.B. ${l.lastOrNull()?.title}")
            cmd("NEXT_HIT"); watch(15, "mix-weiter $name")
        }
        summary()
    }

    /**
     * Normale App wie ein neugieriger Nutzer: jeder Reiter, jeder antippbare Knopf (je Reiter bis 14), zurück;
     * danach 1500 zufällige Eingaben (Android-Monkey). Gesucht: Abstürze, "reagiert nicht", hängengebliebene Fremd-Apps.
     */
    @Test fun alles() { try { allesBody() } catch (e: Throwable) { Log.i(tag, "TESTFEHLER alles: $e"); try { summary() } catch (_: Throwable) {} } }
    private fun allesBody() {
        setup()
        val d = device()
        val pkg = inst.targetContext.packageName
        d.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
        if (d.findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { d.pressBack(); Thread.sleep(1500) }
        fun crashed(): Boolean = d.findObject(androidx.test.uiautomator.By.textContains("keeps stopping")) != null ||
            d.findObject(androidx.test.uiautomator.By.textContains("isn't responding")) != null ||
            d.findObject(androidx.test.uiautomator.By.textContains("hat angehalten")) != null
        var fehler = 0
        for (tab in listOf("Start", "Musik", "Hörspiele", "Bibliothek", "Mehr")) {
            tapText(tab); Thread.sleep(3000)
            val n = d.findObjects(androidx.test.uiautomator.By.pkg(pkg).clickable(true)).size
            Log.i(tag, "ALLES Reiter $tab: $n antippbare Elemente")
            for (i in 0 until minOf(n, 14)) {
                try {
                    val list = d.findObjects(androidx.test.uiautomator.By.pkg(pkg).clickable(true))
                    val el = list.getOrNull(i) ?: break
                    val name = (el.text ?: el.contentDescription ?: el.className ?: "?").toString().take(40)
                    if (name.contains("Beenden", true) || name.contains("Löschen", true) || name.contains("Zurücksetzen", true)) continue
                    el.click(); Thread.sleep(2500)
                    val cur = d.currentPackageName
                    if (crashed() || cur != pkg) { fehler++; Log.i(tag, "ALLES-FEHLER $tab/$name: Paket jetzt $cur, Absturz=${crashed()}") ; if (crashed()) d.findObject(androidx.test.uiautomator.By.textContains("OK"))?.click() }
                    else Log.i(tag, "ALLES ok $tab/$name")
                    d.pressBack(); Thread.sleep(800)
                    if (d.currentPackageName != pkg) { d.pressBack(); Thread.sleep(500); ActivityScenario.launch(MainActivity::class.java); Thread.sleep(2000) }
                    tapText(tab); Thread.sleep(1000)
                } catch (e: Exception) { Log.i(tag, "ALLES-FEHLER $tab #$i: $e") ; fehler++ }
            }
        }
        Log.i(tag, "ALLES Rundgang fertig, Fehler=$fehler")
        val out = d.executeShellCommand("monkey -p $pkg --throttle 250 --ignore-timeouts --ignore-security-exceptions -s 7 -v 1200")
        val lines = out.lines()
        Log.i(tag, "MONKEY Ende: " + lines.filter { it.contains("Events injected") || it.contains("CRASH") || it.contains("ANR") || it.contains("Exception") }.take(12))
        Thread.sleep(2000)
        summary()
    }

    /** Nur Zufalls-Eingaben (Android-Monkey) auf die App, ohne Player-Verbindung: Abstürze und Hänger finden. */

    /** Der versteckte 20-Minuten-Selbsttest der App, genau wie ihn Betreiber startet (7x auf die Version tippen). Protokoll im Logcat (HRTEST). */
    @Test fun selbsttest() {
        try {
            setup()
            val d = device()
            d.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
            if (d.findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { d.pressBack(); Thread.sleep(1500) }
            d.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 60_000)
            if (!tapText("Mehr")) tapDesc("Mehr")
            Thread.sleep(2500)
            val sel = androidx.test.uiautomator.By.textContains("Entwickelt von")
            val v = d.findObject(sel)
            if (v == null) {
                val texts = d.findObjects(androidx.test.uiautomator.By.pkg(inst.targetContext.packageName)).mapNotNull { it.text ?: it.contentDescription }.filter { it.isNotBlank() }.distinct().take(30)
                Log.i(tag, "TESTFEHLER selbsttest: Version-Zeile nicht gefunden, sichtbar: $texts"); return
            }
            repeat(7) { d.findObject(sel)?.click(); Thread.sleep(150) }
            Thread.sleep(1000)
            if (!tapText("20-Min-Selbsttest starten", contains = true)) { Log.i(tag, "TESTFEHLER selbsttest: Menue nicht geoeffnet"); return }
            Thread.sleep(2000)
            tapText("OK")
            Log.i(tag, "SELBSTTEST gestartet")
            repeat(21) { Thread.sleep(60_000); if (it % 5 == 4) Log.i(tag, "SELBSTTEST laeuft, Minute ${it + 1}") }
            Log.i(tag, "SELBSTTEST fertig")
        } catch (e: Throwable) { Log.i(tag, "TESTFEHLER selbsttest: $e") }
    }


    /** Breiter Alltags-Test: Hintergrund, Bildschirm aus, Medientasten, Netz weg, Drehen, Benachrichtigungen, App neu starten. Prüft jeweils, ob wirklich Ton läuft. */
    @Test fun breit() {
        try {
            setup()
            val d = device()
            d.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
            if (d.findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { d.pressBack(); Thread.sleep(1500) }
            fun check(label: String, sec: Int, expectPlaying: Boolean = true) {
                var on = 0
                for (i in 0 until sec) {
                    var pl = false; inst.runOnMainSync { pl = c.isPlaying }
                    if (pl) on++
                    Thread.sleep(1000)
                }
                val ok = if (expectPlaying) on >= sec * 7 / 10 else on <= sec * 3 / 10
                Log.i(tag, "CHECK ${if (ok) "OK" else "CHECKFEHLER"} $label: spielt $on von $sec s (erwartet: ${if (expectPlaying) "spielt" else "pausiert"})")
            }
            cmd("HITMIX", Bundle().apply { putString("genre", "") })
            check("Hit-Mix Start", 45)
            d.pressHome(); check("App im Hintergrund", 60)
            ActivityScenario.launch(MainActivity::class.java); Thread.sleep(2000); check("App wieder vorn", 15)
            sh("input keyevent KEYCODE_SLEEP"); check("Bildschirm aus", 45)
            sh("input keyevent KEYCODE_WAKEUP"); sh("wm dismiss-keyguard"); Thread.sleep(1500); check("Bildschirm wieder an", 15)
            sh("input keyevent KEYCODE_MEDIA_PAUSE"); check("Medientaste Pause", 10, false)
            sh("input keyevent KEYCODE_MEDIA_PLAY_PAUSE"); check("Medientaste Play/Pause (Kopfhörer)", 20)
            sh("cmd statusbar expand-notifications"); check("Benachrichtigungen offen", 8)
            sh("cmd statusbar collapse"); Thread.sleep(500)
            sh("settings put system accelerometer_rotation 0"); sh("settings put system user_rotation 1"); check("Querformat", 15)
            sh("settings put system user_rotation 0"); check("Hochformat", 12)
            sh("svc wifi disable"); sh("svc data disable"); check("Netz weg (25 s)", 25, false)
            sh("svc wifi enable"); sh("svc data enable"); check("Netz zurück", 60)
            cmd("NEXT_HIT"); check("Weiter nach Netzausfall", 25)
            sh("am force-stop ${inst.targetContext.packageName}"); Thread.sleep(3000)
            ActivityScenario.launch(MainActivity::class.java); Thread.sleep(6000)
            val live = d.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
            Log.i(tag, "CHECK ${if (live) "OK" else "CHECKFEHLER"} App neu gestartet: Startseite mit LIVE-Karten $live")
            Log.i(tag, "CHECK fertig")
        } catch (e: Throwable) { Log.i(tag, "TESTFEHLER breit: $e") }
    }

    @Test fun affe() {
        val pkg = inst.targetContext.packageName
        sh("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        val pfd = inst.uiAutomation.executeShellCommand("monkey -p $pkg --throttle 300 --ignore-timeouts --ignore-security-exceptions -s 11 -v 1500")
        val out = FileInputStream(pfd.fileDescriptor).use { String(it.readBytes()) }
        Log.i(tag, "MONKEY Ende: " + out.lines().filter { it.contains("Events injected") || it.contains("CRASH") || it.contains("ANR") || it.contains("Exception") || it.contains("Monkey finished") }.take(14))
    }

    /** Bildschirmfoto klein (JPEG) als Text ins Protokoll, damit man die Oberfläche ansehen kann. */
    private fun shot(name: String) {
        try {
            val f = java.io.File(inst.targetContext.cacheDir, "s.png")
            device().takeScreenshot(f)
            val bmp = android.graphics.BitmapFactory.decodeFile(f.path) ?: return
            val sm = android.graphics.Bitmap.createScaledBitmap(bmp, bmp.width * 4 / 10, bmp.height * 4 / 10, true)
            val out = java.io.ByteArrayOutputStream()
            sm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 55, out)
            val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            b64.chunked(3000).forEachIndexed { i, part -> Log.i(tag, "SHOT $name $i $part") }
            Log.i(tag, "SHOT $name END")
        } catch (e: Exception) { Log.i(tag, "SHOT Fehler $e") }
    }

    /** Nur die Fenster Neuerungen und Diagnose fotografieren (nach einem kurzen Hit-Mix, damit die Diagnose Einträge hat). */
    @Test fun fenster() {
        setup()
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("Willkommen")), 20_000)
        if (device().findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { device().pressBack(); Thread.sleep(1500) }
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 60_000)
        tapText("Hit-Mix"); Thread.sleep(8000)
        tapDesc("Weiter"); Thread.sleep(6000)
        tapDesc("Weiter"); Thread.sleep(6000)
        shot("0-nach-weiter")
        tapText("Mehr"); Thread.sleep(3000)
        tapText("Neuerungen"); Thread.sleep(1500); shot("a-neuerungen")
        tapText("Früher", contains = true); Thread.sleep(1500); shot("b-frueher")
        device().pressBack(); Thread.sleep(1000)
        device().swipe(540, 1800, 540, 900, 20); Thread.sleep(800)
        tapText("Diagnose", contains = true); Thread.sleep(1500); shot("c-diagnose")
    }

    /** Aussehen: alle Bereiche der App durchklicken und fotografieren. */
    @Test fun ansicht() {
        setup()
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("Willkommen")), 20_000)
        shot("0-willkommen")
        if (device().findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { device().pressBack(); Thread.sleep(1500) }
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 60_000)
        Thread.sleep(5000)
        shot("1-start")
        for ((i, tab) in listOf("Musik", "Hörspiele", "Bibliothek", "Mehr").withIndex()) {
            tapText(tab); Thread.sleep(4000); shot("${i + 2}-$tab")
        }
        tapText("Musik"); Thread.sleep(2000)
        tapText("Lied, Künstler oder Sender"); Thread.sleep(1000)
        device().executeShellCommand("input text eminem"); device().pressEnter(); Thread.sleep(12000)
        shot("6-suche")
        device().pressBack(); Thread.sleep(1000)
        tapText("Start"); Thread.sleep(2000)
        tapText("Hit-Mix"); Thread.sleep(20000)
        shot("7-hitmix")
        tapDesc("Weiter"); Thread.sleep(5000); shot("8-weiter")
    }

    /** Mehr-Seite: jeden Eintrag öffnen, Schalter umlegen und zurück; App darf nie abstürzen, Fenster muss aufgehen. */
    @Test fun mehr() {
        setup()
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("Willkommen")), 20_000)
        if (device().findObject(androidx.test.uiautomator.By.textContains("Willkommen bei Hitradar")) != null) { device().pressBack(); Thread.sleep(1500) }
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 60_000)
        val pkg = inst.targetContext.packageName
        fun alive() = device().hasObject(androidx.test.uiautomator.By.pkg(pkg))
        fun find(t: String): Boolean {
            repeat(6) { device().swipe(540, 800, 540, 1600, 60); Thread.sleep(400) }   // erst nach oben (langsam, kein Fling)
            repeat(14) {
                if (device().findObject(androidx.test.uiautomator.By.text(t)) != null) return true
                device().swipe(540, 1500, 540, 900, 80); Thread.sleep(500)
            }
            Log.i(tag, "CHECK MEHRTEXTE: " + device().findObjects(androidx.test.uiautomator.By.pkg(pkg)).mapNotNull { it.text }.filter { it.isNotBlank() }.distinct().take(30))
            return false
        }
        var okN = 0; var badN = 0
        // Eintrag liegt evtl. in einer einklappbaren Gruppe: Gruppe antippen (öffnet oder schließt), notfalls ein zweites Mal
        fun reach(group: String?, item: String): Boolean {
            tapText("Mehr"); Thread.sleep(1200)
            if (group == null) return find(item)
            if (!find(group)) return false
            if (find(item)) return true
            val g = device().findObject(androidx.test.uiautomator.By.text(group))
            Log.i(tag, "CHECK Gruppe $group: Knoten ${g != null} klickbar ${g?.isClickable} Eltern klickbar ${g?.parent?.isClickable}")
            (g?.parent?.takeIf { it.isClickable } ?: g)?.click(); Thread.sleep(1500)
            return find(item)
        }
        val sheets = listOf(
            null to "Mix-Regeln", "Wiedergabe" to "Sender aus welchen Ländern", "Wiedergabe" to "Audioqualität", "Wiedergabe" to "Klang",
            "Wiedergabe" to "Meine Musik-Apps", "Hit-Mix und Werbung" to "Verkehr im Auto", "Darstellung" to "Design",
            "Darstellung" to "Schriftgröße", "Darstellung" to "Startseite anpassen", "Hilfe" to "Neuerungen", "Hilfe" to "Diagnose (Wechsel-Protokoll)")
        for ((group, name) in sheets) {
            if (!reach(group, name)) { Log.i(tag, "CHECK CHECKFEHLER Mehr: Eintrag fehlt: $name"); badN++; continue }
            tapText(name); Thread.sleep(2000)
            val ok = alive()
            Log.i(tag, "CHECK ${if (ok) "OK" else "CHECKFEHLER"} Mehr: $name geöffnet, App läuft $ok")
            if (ok) okN++ else badN++
            shot("mehr-" + name.take(12).replace(' ', '_'))
            device().pressBack(); Thread.sleep(800)
            if (!alive()) { badN++; break }
        }
        // Schalter: zweimal umlegen
        for ((group, name) in listOf("Hit-Mix und Werbung" to "Werbung stumm schalten", "Wiedergabe" to "Lautstärke angleichen", "Darstellung" to "Kompakte Ansicht")) {
            if (!reach(group, name)) { Log.i(tag, "CHECK CHECKFEHLER Mehr: Schalter fehlt: $name"); badN++; continue }
            tapText(name); Thread.sleep(1200)
            if (reach(group, name)) { tapText(name); Thread.sleep(1200) }
            val ok = alive()
            Log.i(tag, "CHECK ${if (ok) "OK" else "CHECKFEHLER"} Mehr: Schalter $name umgelegt, App läuft $ok")
            if (ok) okN++ else badN++
        }
        Log.i(tag, "SUMMARY mehr: OK $okN, Fehler $badN")
    }

    /**
     * Balken nach Liedende: Live-Sender (mit Liedanfang vom Server) einzeln hören, pro Sekunde messen, ob bei Sprache der
     * Mini-Player-Balken noch zu sehen ist. Nur Zahlen, kein Ton gespeichert.
     */
    @Test fun balken() { try { balkenBody() } catch (e: Throwable) { Log.i(tag, "CHECK TESTFEHLER balken: $e") } }
    private fun balkenBody() {
        setup()
        device().wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.textContains("LIVE")), 90_000)
        var stations = emptyList<LiveIndex.Now>()
        for (i in 0 until 40) {
            stations = LiveIndex.fresh().filter { LiveIndex.isMusic(it.title) && LiveIndex.sinceKnown(it) && it.station.url.startsWith("http") }
                .sortedBy { System.currentTimeMillis() - it.since }.take(5)
            if (stations.size >= 3) break
            Thread.sleep(3000)
        }
        Log.i(tag, "CHECK BALKEN Sender: ${stations.map { it.station.name }}")
        var secs = 0; var barSecs = 0; var talkSecs = 0; var talkBar = 0; var sensing = 0; var sensingTalk = 0
        for (n in stations) {
            inst.runOnMainSync { c.setMediaItem(n.station.toEntry(n.title).toMediaItem()); c.prepare(); c.play() }
            for (i in 0 until 240) {
                Thread.sleep(1000); secs++
                var bar = false
                scenario?.onActivity { a -> bar = a.findViewById<android.view.View>(R.id.miniProgress).visibility == android.view.View.VISIBLE }
                val known = NowSong.known() && !NowSong.overrun()
                val talk = SoundSense.mostlyTalk(8_000L) && !SoundSense.musicFor(3_000L)
                if (SoundSense.active) sensing++
                if (bar) barSecs++
                if (talk) { talkSecs++; if (SoundSense.active) sensingTalk++ }
                if (bar && talk) { talkBar++; if (talkBar % 10 == 1) Log.i(tag, "CHECK BALKEN sichtbar trotz Sprache: ${NowSong.title} ${NowSong.elapsed() / 1000}s von ${NowSong.durMs / 1000}s known=$known aktiv=${SoundSense.active}") }
            }
        }
        Log.i(tag, "CHECK SUMMARY balken: $secs s gehört, Balken sichtbar $barSecs s, Klang-Erkennung aktiv $sensing s, Sprache erkannt $talkSecs s (davon bei aktiver Erkennung $sensingTalk s), Balken sichtbar bei Sprache $talkBar s")
        Log.i(tag, "SUMMARY balken: $secs s, Balken $barSecs s, Erkennung aktiv $sensing s, Sprache $talkSecs s, Balken bei Sprache $talkBar s")
    }
    private fun summary() {
        fun block(name: String, list: List<Tick>) {
            val playing = list.filter { it.playing }
            val audibleTalk = playing.count { it.state == SoundSense.State.TALK && it.vol > 0.01f }
            val mutedTalk = playing.count { it.state == SoundSense.State.TALK && it.vol <= 0.01f }
            val nonMusicTitle = playing.count { it.vol > 0.01f && it.title != null && !MixLogic.isMusicTitle(it.title!!) }
            val stalled = list.count { !it.playing }
            var longest = 0; var run = 0
            for (t in list) { if (t.playing && t.state == SoundSense.State.TALK && t.vol > 0.01f) { run++; if (run > longest) longest = run } else run = 0 }
            val switches = list.zipWithNext().count { (a, b) -> a.station != b.station }
            Log.i(tag, "SUMMARY $name: ${list.size} s, spielt ${playing.size} s, nicht spielend $stalled s, " +
                "Sprache hoerbar $audibleTalk s (laengste Folge $longest s), Sprache stumm gestellt $mutedTalk s, " +
                "Nicht-Lied-Titel hoerbar $nonMusicTitle s, Senderwechsel $switches")
        }
        block("GESAMT", ticks)
        for (l in ticks.map { it.label }.distinct()) block(l, ticks.filter { it.label == l })
    }
}
