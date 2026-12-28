package de.gamingdoodz.radiofinder

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Vorhören: hört einen Sender kurz stumm an (zweiter Player, Lautstärke 0, ca. 5 s), bevor der Mix dorthin wechselt,
 * und sagt, ob dort gerade Musik oder Sprache/Werbung läuft. Nichts wird gespeichert oder weitergegeben,
 * der Player wird gleich wieder geschlossen. Gleiche Schwellen wie [SoundSense].
 */
@OptIn(UnstableApi::class)
class SoundProbe(private val context: Context) {
    private val RATE = 16_000
    private val WINDOW = 15_600
    private var srcRate = 0
    private var channels = 1
    private var pcm16 = false
    private var step = 1.0
    private var phase = 0.0
    private var sum = 0f
    private var count = 0
    private val buf = FloatArray(WINDOW)
    private var fill = 0
    private val windows = java.util.concurrent.ConcurrentLinkedQueue<FloatArray>()

    private val sink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            srcRate = sampleRateHz; channels = channelCount.coerceAtLeast(1); pcm16 = encoding == C.ENCODING_PCM_16BIT
            step = if (sampleRateHz > 0) RATE.toDouble() / sampleRateHz else 1.0
            phase = 0.0; sum = 0f; count = 0; fill = 0
        }
        override fun handleBuffer(buffer: ByteBuffer) {
            if (!pcm16 || srcRate <= 0 || windows.size >= 3) return
            val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val fb = 2 * channels
            var pos = b.position()
            while (pos + fb <= b.limit() && fill < WINDOW) {
                var s = 0f
                for (ch in 0 until channels) s += b.getShort(pos + 2 * ch) / 32768f
                sum += s / channels; count++; pos += fb; phase += step
                if (phase >= 1.0) { phase -= 1.0; buf[fill++] = sum / count; sum = 0f; count = 0 }
            }
            if (fill >= WINDOW) { windows.add(buf.copyOf()); fill = 0 }
        }
    }

    /** MUSIC, TALK oder UNKNOWN (auch bei jedem Fehler: dann nicht ablehnen). */
    companion object {
        @Volatile var inCar = false
        @Volatile var active = false   // gerade läuft ein stummes Vorhören (für die Diagnose bei Tonaussetzern)
        private var cached: Interpreter? = null   // Modell einmal laden statt bei jedem Vorhören (spart CPU/Akku)
    }

    suspend fun listen(url: String, onTitle: ((String) -> Unit)? = null): SoundSense.State {
        if (inCar) { if (TestLog.on(context)) TestLog.add(context, "PROBE ${TestLog.stamp()} im Auto übersprungen"); return SoundSense.State.UNKNOWN }
        if (TestLog.on(context)) TestLog.add(context, "PROBE ${TestLog.stamp()} zweiter Player startet")
        var player: ExoPlayer? = null
        active = true
        try {
            val factory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(c: Context, f: Boolean, p: Boolean): AudioSink = DefaultAudioSink.Builder(c)
                    .setEnableFloatOutput(f).setEnableAudioTrackPlaybackParams(p)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(sink))).build()
            }
            withContext(Dispatchers.Main) {
                player = ExoPlayer.Builder(context, factory)
                    .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(2_000, 4_000, 1_000, 1_000).build())   // nur wenige Sekunden laden (spart Daten)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context)))
                    .setLooper(Looper.getMainLooper()).build().apply {
                        volume = 0f
                        if (onTitle != null) addListener(object : androidx.media3.common.Player.Listener {
                            override fun onMediaMetadataChanged(m: androidx.media3.common.MediaMetadata) {
                                m.title?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { runCatching { onTitle(it) } }
                            }
                        })
                        setMediaItem(MediaItem.fromUri(url)); prepare(); playWhenReady = true
                    }
            }
            var waited = 0
            while (windows.size < 3 && waited < 8_000) { delay(250); waited += 250 }
            val list = windows.toList()
            if (list.size < 2) return SoundSense.State.UNKNOWN
            return withContext(Dispatchers.Default) { classify(list) }
        } catch (_: Throwable) {
            return SoundSense.State.UNKNOWN
        } finally {
            active = false
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { try { player?.release() } catch (_: Throwable) {} }
        }
    }

    private fun classify(list: List<FloatArray>): SoundSense.State {
        try { return synchronized(SoundProbe::class.java) { classifyWith(list) } } catch (_: Throwable) { cached = null; return SoundSense.State.UNKNOWN }
    }

    private fun classifyWith(list: List<FloatArray>): SoundSense.State {
        try {
            val ip = cached ?: run {
                val bytes = context.assets.open("yamnet.tflite").use { it.readBytes() }
                val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
                Interpreter(model, Interpreter.Options().setNumThreads(1)).also { cached = it }
            }
            val shape = ip.getInputTensor(0).shape()
            if (shape.size != 1 || shape[0] != WINDOW) { ip.resizeInput(0, intArrayOf(WINDOW)); ip.allocateTensors() }
            val inp = ByteBuffer.allocateDirect(WINDOW * 4).order(ByteOrder.nativeOrder())
            val out = ByteBuffer.allocateDirect(ip.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
            var talk = 0; var music = 0
            for (w in list) {
                inp.clear(); for (v in w) inp.putFloat(v); inp.rewind(); out.clear()
                ip.run(inp, out); out.rewind()
                val n = out.capacity() / 4
                if (n < 277) continue
                val sc = FloatArray(n) { out.getFloat() }
                val speech = (0..3).maxOf { sc[it] }
                val mus = maxOf((132..276).maxOf { sc[it] }, (24..31).maxOf { sc[it] })
                if (mus >= 0.45f && speech < 0.35f) music++
                else if (speech >= 0.45f && speech >= mus * 0.7f) talk++
            }
            return when {
                talk * 2 > list.size -> SoundSense.State.TALK
                music * 2 >= list.size -> SoundSense.State.MUSIC
                else -> SoundSense.State.UNKNOWN
            }
        } catch (_: Throwable) {
            cached = null
            return SoundSense.State.UNKNOWN
        }
    }
}
