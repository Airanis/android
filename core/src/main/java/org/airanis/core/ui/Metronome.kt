package org.airanis.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.airanis.core.R
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The metronome widget (type "metronome": {"bpm", "beats", "subdivision", "accent", "controls"}); "controls": chips to
 * change the beats of the bar and the subdivision. The clicks are written into one
 * continuous audio stream, sample by sample, so the tempo does not drift with the screen or the threads; the beat shown
 * follows what the speaker is actually playing. One metronome sounds at a time in the app.
 */
object Metronome {
    private const val RATE = 44100
    @Volatile private var running: Player? = null

    fun view(c: Context, d: JSONObject): View = MetronomeView(c, d)

    /** Stops whatever metronome is sounding (leaving the screen, another metronome starting). */
    fun stop() { running?.stop(); running = null }

    class Player(val bpm: Int, val beats: Int, val subdivision: Int, val accent: Boolean) {
        val ticksPerBar = beats * subdivision
        private val samplesPerTick = (RATE * 60.0 / bpm / subdivision).toInt()
        private val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2)
            .build()
        @Volatile private var on = true

        private fun click(freq: Double, gain: Double) = ShortArray(samplesPerTick).also { buf ->
            val n = minOf(samplesPerTick, RATE * 30 / 1000)               // 30 ms of sound, then silence
            for (i in 0 until n) buf[i] = (sin(2 * PI * freq * i / RATE) * exp(-i / (RATE * 0.006)) * gain * Short.MAX_VALUE).toInt().toShort()
        }

        fun start() {
            val strong = click(1760.0, 0.9)
            val beat = click(1175.0, 0.65)
            val sub = click(880.0, 0.35)
            track.play()
            Thread({
                var tick = 0
                while (on) {
                    val buf = when {
                        tick % ticksPerBar == 0 && accent -> strong
                        tick % subdivision == 0 -> beat
                        else -> sub
                    }
                    if (track.write(buf, 0, buf.size) < 0) break
                    tick++
                }
            }, "airanis-metronome").apply { priority = Thread.MAX_PRIORITY }.start()
        }

        /** The tick being heard (from the speaker's position, not from what was written). */
        fun heardTick(): Int = runCatching { (track.playbackHeadPosition.toLong() and 0xffffffffL) / samplesPerTick }.getOrDefault(0L).toInt()

        fun stop() {
            on = false
            runCatching { track.pause(); track.flush(); track.release() }
        }
    }

    private class MetronomeView(c: Context, d: JSONObject) : LinearLayout(c) {
        private var bpm = d.optInt("bpm", 100).coerceIn(20, 300)
        private var beats = d.optInt("beats", 4).coerceIn(1, 16)
        private var subdivision = d.optInt("subdivision", 1).coerceIn(1, 4)
        private val accent = d.optBoolean("accent", true)
        private var player: Player? = null
        private val taps = ArrayDeque<Long>()
        private val tempo = Ui.text(c, "", Ui.T.DISPLAY).apply { gravity = Gravity.CENTER }
        private val dots = Dots(c)
        /** With "controls": the beats of the bar and the subdivision (quarter, eighths, triplets, sixteenths). */
        private val controls = Ui.column(c)
        private lateinit var play: TextView

        init {
            orientation = VERTICAL
            addView(tempo, Ui.lp())
            addView(dots, Ui.lp(h = Ui.dp(c, 28)))
            addView(Ui.row(c).apply {
                gravity = Gravity.CENTER
                listOf(-5, -1, 1, 5).forEach { step ->
                    addView(Ui.chip(c, if (step > 0) "+$step" else "$step", false) { setBpm(bpm + step) },
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = Ui.dp(c, 6) })
                }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 6) })
            addView(Ui.row(c).apply {
                gravity = Gravity.CENTER
                play = Ui.button(c, c.getString(R.string.airanis_metronome_start)) { toggle() }
                addView(play, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = Ui.dp(c, 8) })
                addView(Ui.button(c, c.getString(R.string.airanis_metronome_tap), false) { tap() }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
            if (d.optBoolean("controls")) addView(controls, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
            show()
        }

        private fun drawControls() {
            val c = context
            controls.removeAllViews()
            controls.addView(FlowLayout(c).apply {
                listOf(2, 3, 4, 5, 6, 7).forEach { n -> addView(Ui.chip(c, c.getString(R.string.airanis_metronome_beats, n), n == beats) {
                    beats = n; show(); if (player != null) { halt(); begin() }
                }) }
            }, Ui.lp())
            controls.addView(FlowLayout(c).apply {
                listOf(1 to "♩", 2 to "♫", 3 to "3", 4 to "♬").forEach { (n, label) -> addView(Ui.chip(c, label, n == subdivision) {
                    subdivision = n; show(); if (player != null) { halt(); begin() }
                }) }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 4) })
        }

        private fun show() {
            tempo.text = context.getString(R.string.airanis_metronome_tempo, bpm, beats)
            dots.count = beats
            drawControls()
            dots.invalidate()
        }

        private fun setBpm(v: Int) {
            bpm = v.coerceIn(20, 300)
            show()
            if (player != null) { halt(); begin() }
        }

        /** Tap tempo: the mean of the last taps, a pause of more than 2 s starts again. */
        private fun tap() {
            val now = SystemClock.elapsedRealtime()
            if (taps.isNotEmpty() && now - taps.last() > 2000) taps.clear()
            taps.addLast(now)
            while (taps.size > 6) taps.removeFirst()
            if (taps.size >= 3) setBpm((60000.0 * (taps.size - 1) / (taps.last() - taps.first())).toInt())
        }

        private fun toggle() = if (player == null) begin() else halt()

        private fun begin() {
            stop()
            player = Player(bpm, beats, subdivision, accent).also { running = it; it.start() }
            play.text = context.getString(R.string.airanis_metronome_stop)
            dots.postOnAnimation(frame)
        }

        private fun halt() {
            player?.let { if (running === it) stop() else it.stop() }
            player = null
            play.text = context.getString(R.string.airanis_metronome_start)
            dots.current = -1
            dots.invalidate()
        }

        private val frame: Runnable = object : Runnable {
            override fun run() {
                val p = player ?: return
                if (running !== p) { halt(); return }                       // another metronome took over
                dots.current = p.heardTick() % p.ticksPerBar / subdivision
                dots.invalidate()
                dots.postOnAnimation(this)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            halt()
        }
    }

    /** One dot per beat of the bar; the first bigger (the accent), the one heard filled. */
    private class Dots(c: Context) : View(c) {
        var count = 4
        var current = -1
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val r = Ui.dpf(context, 7f)
            val gap = Ui.dpf(context, 22f)
            val x0 = width / 2f - gap * (count - 1) / 2f
            for (i in 0 until count) {
                paint.color = if (i == current) Ui.accent(context) else Ui.line(context)
                canvas.drawCircle(x0 + i * gap, height / 2f, if (i == 0) r * 1.3f else r, paint)
            }
        }
    }
}
