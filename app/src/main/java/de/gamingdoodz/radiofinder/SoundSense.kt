package de.gamingdoodz.radiofinder

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * Klang-Erkennung auf dem Handy mit YAMNet (Google, Apache 2.0, ~4 MB): hört, ob gerade Musik oder Sprache läuft.
 * Läuft nur kurz nach dem Umschalten und während "Werbung stumm" (höchstens ~3 Minuten), alle 2 s ein Stück von 1 s.
 * Nichts wird gespeichert oder verschickt, kein Server.
 */
@OptIn(UnstableApi::class)
object SoundSense : TeeAudioProcessor.AudioBufferSink {
    private const val RATE = 16_000
    private const val WINDOW = 15_600          // 0,975 s bei 16 kHz (YAMNet-Eingabe)
    private const val EVERY_MS = 1_000L

    enum class State { MUSIC, TALK, UNKNOWN }

    /** Soll gerade zugehört werden? (setzt PlaybackService) */
    @Volatile var active = false
        set(v) {
            if (field != v) {
                field = v
                if (!v) fill = 0
                // Nach einer Pause neu anfangen: ein alter Stand ("Musik seit 3 Min.") wäre falsch
                else { state = State.UNKNOWN; streakSince = System.currentTimeMillis(); synchronized(history) { history.clear() }; synchronized(recentScores) { recentScores.clear() } }
            }
        }

    /** Im Auto seit 20 s sicher Musik: nur alle 3,5 s hören. Bildschirm aus und seit 10 s sicher Musik: nur alle 2,5 s hören (spart Akku; Pausen erkennt der billige Pegel-Test weiter sofort). */
    @Volatile var relaxed = false

    @Volatile private var failed = false
    @Volatile private var busy = false
    @Volatile private var lastRun = 0L
    @Volatile private var appContext: Context? = null

    // Ergebnis: seit wann ununterbrochen Musik bzw. Sprache
    @Volatile var state = State.UNKNOWN
        private set
    @Volatile private var streakSince = 0L

    private var srcRate = 0
    private var channels = 0
    private var pcm16 = false
    private var step = 1.0
    private var phase = 0.0
    private var sum = 0f
    private var count = 0
    private val buf = FloatArray(WINDOW)
    @Volatile private var fill = 0

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "Klangerkennung").apply { priority = Thread.MIN_PRIORITY } }
    private var interpreter: Interpreter? = null
    private var input: ByteBuffer? = null
    private var output: ByteBuffer? = null

    fun init(c: Context) { appContext = c.applicationContext }

    /** Pegel der Musik auf diesem Sender (dBFS, gleitender Mittelwert) und wie viele Stücke gemessen wurden. */
    @Volatile var musicDb = Float.NaN
        private set
    @Volatile var musicDbCount = 0
        private set

    /** Neuer Sender: altes Ergebnis vergessen. */
    /** Seit dem Senderwechsel schon mindestens 4 s am Stück Musik gehört: dann nie mehr aus gelernter Werbedauer stumm. */
    @Volatile var musicHeardSinceReset = false
    fun reset() { musicHeardSinceReset = false; quietAt = 0L; state = State.UNKNOWN; streakSince = 0L; fill = 0; lastRun = 0L; musicDb = Float.NaN; musicDbCount = 0; synchronized(history) { history.clear() }; synchronized(recentScores) { recentScores.clear() } }

    /** Die letzten Ergebnisse (Zeit, Ergebnis), für "überwiegend Sprache" auch über kurze Wackler hinweg. */
    private val history = ArrayDeque<Pair<Long, State>>()
    private val recentScores = ArrayDeque<FloatArray>()

    /**
     * Überwiegend Sprache in den letzten ms (mindestens 60 % Sprache, kaum Musik)? Moderation über einem
     * Musikbett schwankt zwischen "Sprache" und "unklar" – talkFor() bräche dann jedes Mal ab.
     */
    fun mostlyTalk(ms: Long): Boolean = synchronized(history) {
        val since = System.currentTimeMillis() - ms
        val recent = history.filter { it.first >= since }
        if (recent.size < (ms / EVERY_MS * 0.6).toInt().coerceAtLeast(2)) return false
        val talk = recent.count { it.second == State.TALK }
        val music = recent.count { it.second == State.MUSIC }
        talk >= recent.size * 0.6 && music <= recent.size / 5
    }

    /**
     * Überwiegend Musik in den letzten ms (mindestens die Hälfte Musik, kaum Sprache)? Gesang, leise Stellen oder ein
     * Übergang werden kurz als "unklar" erkannt – musicFor() allein hielte ein laufendes Lied dann schon für vorbei.
     */
    fun mostlyMusic(ms: Long): Boolean = synchronized(history) {
        val since = System.currentTimeMillis() - ms
        val recent = history.filter { it.first >= since }
        if (recent.size < (ms / EVERY_MS * 0.6).toInt().coerceAtLeast(2)) return false
        val music = recent.count { it.second == State.MUSIC }
        val talk = recent.count { it.second == State.TALK }
        music >= recent.size * 0.5 && talk <= recent.size / 5
    }

    /** Läuft seit mindestens ms ununterbrochen Musik? */
    fun musicFor(ms: Long) = state == State.MUSIC && System.currentTimeMillis() - streakSince >= ms

    // ---------- Pause zwischen zwei Liedern am Pegel erkennen (läuft bei jedem Tonstück mit, sehr billig) ----------
    // YAMNet schaut nur alle 2 s auf knapp 1 s Ton und verpasst die kurze Lücke zwischen zwei Liedern oft.
    // Darum zusätzlich der Pegel in 1/8-s-Stücken: fällt er deutlich unter die gewohnte Musik-Lautstärke, war das eine Pause.
    @Volatile private var quietAt = 0L
    private var lvlSum = 0.0
    private var lvlN = 0
    private var lvlFrames = 0

    /** Gab es in den letzten ms eine kurze Pause (Liedwechsel)? */
    fun quietWithin(ms: Long) = quietAt > 0 && System.currentTimeMillis() - quietAt <= ms

    private fun scanLevel(buffer: ByteBuffer) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = 2 * channels
        val block = (srcRate / 8).coerceAtLeast(1)
        var pos = b.position()
        val end = b.limit()
        while (pos + frameBytes <= end) {
            // Jedes 8. Bild reicht für den Pegel
            if (lvlFrames % 8 == 0) { val v = b.getShort(pos) / 32768.0; lvlSum += v * v; lvlN++ }
            lvlFrames++
            pos += frameBytes
            if (lvlFrames >= block) {
                val db = MixLogic.levelDb(lvlSum, lvlN)
                if (MixLogic.isGap(db, musicDb)) quietAt = System.currentTimeMillis()
                lvlSum = 0.0; lvlN = 0; lvlFrames = 0
            }
        }
    }

    /** Läuft seit mindestens ms ununterbrochen Sprache (ohne Musik)? */
    fun talkFor(ms: Long) = state == State.TALK && System.currentTimeMillis() - streakSince >= ms

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        srcRate = sampleRateHz
        channels = channelCount.coerceAtLeast(1)
        pcm16 = encoding == C.ENCODING_PCM_16BIT
        step = if (sampleRateHz > 0) RATE.toDouble() / sampleRateHz else 1.0
        phase = 0.0; sum = 0f; count = 0; fill = 0
    }

    /** Wird vom Player-Thread mit den Tondaten aufgerufen: muss schnell sein, liest nur. */
    override fun handleBuffer(buffer: ByteBuffer) {
        if (!active || failed || !pcm16 || srcRate <= 0) return
        scanLevel(buffer)
        if (busy) return
        if (fill == 0 && System.currentTimeMillis() - lastRun < (if (SoundProbe.inCar && musicFor(20_000)) 3_500L else if (relaxed && musicFor(10_000)) 2_500L else EVERY_MS)) return
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = 2 * channels
        var pos = b.position()
        val end = b.limit()
        while (pos + frameBytes <= end && fill < WINDOW) {
            var s = 0f
            for (ch in 0 until channels) s += b.getShort(pos + 2 * ch) / 32768f
            sum += s / channels; count++
            pos += frameBytes
            phase += step
            if (phase >= 1.0) {
                phase -= 1.0
                buf[fill++] = sum / count   // Mittelwert = einfacher Tiefpass vor dem Verkleinern auf 16 kHz
                sum = 0f; count = 0
            }
        }
        if (fill >= WINDOW) {
            val copy = buf.copyOf()
            fill = 0
            busy = true
            lastRun = System.currentTimeMillis()
            worker.execute { try { classify(copy) } finally { busy = false } }
        }
    }

    private fun load(): Boolean {
        if (interpreter != null) return true
        val c = appContext ?: return false
        return try {
            val bytes = c.assets.open("yamnet.tflite").use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
            val ip = Interpreter(model, Interpreter.Options().setNumThreads(1))
            val inShape = ip.getInputTensor(0).shape()
            if (inShape.size != 1 || inShape[0] != WINDOW) { ip.resizeInput(0, intArrayOf(WINDOW)); ip.allocateTensors() }
            input = ByteBuffer.allocateDirect(WINDOW * 4).order(ByteOrder.nativeOrder())
            output = ByteBuffer.allocateDirect(ip.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
            interpreter = ip
            true
        } catch (_: Throwable) {
            failed = true   // Handy kann es nicht: einfach ohne Klang-Erkennung weiter
            false
        }
    }

    private fun classify(samples: FloatArray) {
        try {
            if (!active || !load()) return
            val inp = input ?: return
            val out = output ?: return
            inp.clear(); for (v in samples) inp.putFloat(v); inp.rewind()
            out.clear()
            interpreter?.run(inp, out)
            out.rewind()
            val n = out.capacity() / 4
            if (n < 277) return
            val scores = FloatArray(n) { out.getFloat() }
            // YAMNet-Klassen: 0–3 Sprache/Erzählen, 24–31 Gesang, 132–276 Musik und Instrumente
            val sp = (0..3).maxOf { scores[it] }
            val si = (24..31).maxOf { scores[it] }
            val mu = maxOf((132..276).maxOf { scores[it] }, si)
            // Mittel über die letzten 3 Messungen: ein einzelner Ausreißer bei Gesang/Rap kippt nichts
            val sm = synchronized(recentScores) {
                recentScores.addLast(floatArrayOf(sp, mu, si)); while (recentScores.size > 3) recentScores.removeFirst()
                FloatArray(3) { i -> recentScores.map { it[i] }.average().toFloat() }
            }
            val t = NowSong.title
            val now = MixLogic.soundVerdict(sm[0], sm[1], sm[2], t != null && !Ads.isAd(t))
            if (now != state) { state = now; streakSince = lastRun }
            synchronized(history) { history.addLast(lastRun to now); while (history.size > 60) history.removeFirst() }
            // Lautstärke nur bei Musik messen (für gleiche Lautstärke zwischen Sendern)
            if (now == State.MUSIC) {
                val db = MixLogic.rmsDb(samples)
                if (db > -60f) {
                    musicDb = if (musicDb.isNaN()) db else musicDb * 0.7f + db * 0.3f
                    musicDbCount++
                }
            }
        } catch (_: Throwable) {
            failed = true
        }
    }

    fun release() {
        active = false
        worker.execute { try { interpreter?.close() } catch (_: Throwable) {}; interpreter = null }
    }
}
