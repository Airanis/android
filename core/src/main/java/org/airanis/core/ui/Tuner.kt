package org.airanis.core.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.airanis.core.R
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The "tuner" widget: the phone listens and shows the note played and how far it is from true (cents), all on the
 * phone, nothing sent anywhere.
 *
 *     {"tunings": [{"label": str, "notes": [midi, …] (lowest string first; empty: chromatic),
 *                   "transpose": int (a transposing instrument: the note shown is the written one)}],
 *      "a4": 440}
 *
 * Without "tunings", chromatic only. The person's choices (tuning, A4) are kept on the phone. An audio interface on
 * USB (any class-compliant one) is used when plugged in; a stereo one lets the person pick input 1, 2 or both.
 */
object Tuner {
    fun view(c: Context, d: JSONObject): View = TunerView(c, d)

    /** USB audio interfaces: Android drives them alone, they are only found among the inputs to be preferred. */
    object Usb {
        private val TYPES = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET)
        fun input(c: Context): AudioDeviceInfo? = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type in TYPES }
        fun name(c: Context, d: AudioDeviceInfo) = d.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: c.getString(R.string.airanis_usb_interface)
        /** Records in stereo (an empty list means any number of channels). */
        fun stereo(d: AudioDeviceInfo) = d.channelCounts.isEmpty() || d.channelCounts.any { it >= 2 }
    }

    fun hasMic(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Asks for the microphone when not given yet; true when it already is. */
    fun mic(c: Context): Boolean {
        if (hasMic(c)) return true
        (c as? Activity)?.let { ActivityCompat.requestPermissions(it, arrayOf(Manifest.permission.RECORD_AUDIO), 4317) }
        return false
    }

    private fun midi(freq: Double, a4: Double) = 69 + 12 * ln(freq / a4) / ln(2.0)

    private class TunerView(c: Context, d: JSONObject) : LinearLayout(c) {
        private val prefs = c.getSharedPreferences("airanis_tuner", Context.MODE_PRIVATE)
        private val names = c.getString(R.string.airanis_tuner_names).split(',').map { it.trim() }.takeIf { it.size == 12 }
            ?: listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "G♯", "A", "B♭", "B")
        private data class Tuning(val label: String, val notes: List<Int>, val transpose: Int)
        private val tunings: List<Tuning> = listOf(Tuning(c.getString(R.string.airanis_tuner_chromatic), emptyList(), 0)) +
            (d.optJSONArray("tunings")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { t ->
                Tuning(t.optString("label"), t.optJSONArray("notes")?.let { n -> (0 until n.length()).map { n.optInt(it) } }.orEmpty(), t.optInt("transpose"))
            } }.orEmpty())
        private var chosen = prefs.getString("tuning", null)?.let { k -> tunings.indexOfFirst { it.label == k } }?.takeIf { it >= 0 }
            ?: (if (tunings.size > 1) 1 else 0)
        private var a4 = prefs.getInt("a4", d.optInt("a4", 440)).coerceIn(415, 466)
        private var channel = prefs.getInt("channel", 0)
        private var listener: Listener? = null
        private val recent = ArrayDeque<Double>()

        private val note = Ui.text(c, "–", Ui.T.DISPLAY).apply { textSize = 64f; gravity = Gravity.CENTER }
        private val detail = Ui.text(c, c.getString(R.string.airanis_tuner_play), Ui.T.SMALL, Ui.muted(c)).apply { gravity = Gravity.CENTER }
        private val needle = Needle(c)
        private val offBy = Ui.text(c, "", Ui.T.HEADLINE).apply { gravity = Gravity.CENTER }
        private val strings = Ui.row(c).apply { gravity = Gravity.CENTER }
        private val options = Ui.column(c)
        private val start = Ui.button(c, c.getString(R.string.airanis_tuner_start)) { toggle() }

        init {
            orientation = VERTICAL
            addView(note, Ui.lp())
            addView(detail, Ui.lp())
            addView(needle, Ui.lp(h = Ui.dp(c, 80)).apply { topMargin = Ui.dp(c, 10) })
            addView(offBy, Ui.lp().apply { topMargin = Ui.dp(c, 4) })
            addView(strings, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
            addView(start, Ui.lp().apply { topMargin = Ui.dp(c, 12) })
            addView(options, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            draw()
        }

        private fun draw() {
            val c = context
            val t = tunings[chosen]
            strings.removeAllViews()
            t.notes.forEachIndexed { i, m ->
                strings.addView(Ui.text(c, names[Math.floorMod(m, 12)] + (Math.floorDiv(m, 12) - 1), Ui.T.LABEL).apply {
                    gravity = Gravity.CENTER; setPadding(Ui.dp(c, 9), Ui.dp(c, 7), Ui.dp(c, 9), Ui.dp(c, 7))
                    background = Ui.round(Ui.surface2(c), 50f, c)
                }, LayoutParams(-2, -2).apply { if (i > 0) marginStart = Ui.dp(c, 5) })
            }
            options.removeAllViews()
            if (tunings.size > 1) options.addView(FlowLayout(c).apply {
                tunings.forEachIndexed { i, tu -> addView(Ui.chip(c, tu.label, i == chosen) {
                    chosen = i; prefs.edit().putString("tuning", tu.label).apply(); recent.clear(); draw()
                }) }
            }, Ui.lp())
            options.addView(Ui.row(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(c, c.getString(R.string.airanis_tuner_a4, a4), Ui.T.SMALL, Ui.muted(c)), LayoutParams(0, -2, 1f))
                listOf(-1, 1).forEach { s -> addView(Ui.chip(c, if (s > 0) "+1" else "−1", false) {
                    a4 = (a4 + s).coerceIn(415, 466); prefs.edit().putInt("a4", a4).apply(); draw()
                }, LayoutParams(-2, -2).apply { marginStart = Ui.dp(c, 6) }) }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 6) })
            Usb.input(c)?.let { usb ->
                options.addView(Ui.text(c, c.getString(R.string.airanis_tuner_input, Usb.name(c, usb)), Ui.T.SMALL, Ui.muted(c))
                    .apply { setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 4)) }, Ui.lp())
                if (Usb.stereo(usb)) options.addView(FlowLayout(c).apply {
                    listOf(R.string.airanis_tuner_both, R.string.airanis_tuner_input1, R.string.airanis_tuner_input2).forEachIndexed { i, label ->
                        addView(Ui.chip(c, c.getString(label), channel == i) {
                            channel = i; prefs.edit().putInt("channel", i).apply()
                            if (listener != null) { stop(); listen() }
                            draw()
                        })
                    }
                }, Ui.lp())
            }
        }

        private fun toggle() = if (listener == null) listen() else stop()

        private fun listen() {
            if (!mic(context)) return
            val usb = Usb.input(context)
            listener = Listener(usb, if (usb != null && Usb.stereo(usb)) channel else 0) { f -> heard(f) }.also { it.start() }
            start.text = context.getString(R.string.airanis_tuner_stop)
            keepScreenOn = true
        }

        private fun stop() {
            listener?.stop(); listener = null
            start.text = context.getString(R.string.airanis_tuner_start)
            keepScreenOn = false
        }

        private fun heard(f: Double) {
            if (f <= 0) return
            recent.addLast(f); if (recent.size > 5) recent.removeFirst()
            val median = recent.sorted()[recent.size / 2]
            val m = midi(median, a4.toDouble())
            val t = tunings[chosen]
            val target = if (t.notes.isEmpty()) m.roundToInt() else t.notes.minBy { abs(it - m) }
            for (i in 0 until strings.childCount) (strings.getChildAt(i) as? android.widget.TextView)?.let { v ->
                val on = t.notes.getOrNull(i) == target
                v.background = Ui.round(if (on) Ui.accent(context) else Ui.surface2(context), 50f, context)
                v.setTextColor(if (on) 0xFFFFFFFF.toInt() else Ui.fg(context))
            }
            val cents = (m - target) * 100
            val shown = target + t.transpose
            note.text = names[Math.floorMod(shown, 12)]
            detail.text = "${names[Math.floorMod(shown, 12)]}${Math.floorDiv(shown, 12) - 1} · %.1f Hz".format(median) +
                (if (t.transpose != 0) " · " + context.getString(R.string.airanis_tuner_sounding, names[Math.floorMod(target, 12)]) else "")
            val near = if (abs(cents) > 60) null else cents
            needle.cents = near
            offBy.text = when {
                near == null -> context.getString(if (cents > 0) R.string.airanis_tuner_too_high else R.string.airanis_tuner_too_low)
                abs(near) <= 5 -> context.getString(R.string.airanis_tuner_in_tune)
                else -> "%+d cents".format(near.roundToInt())
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            stop()
        }
    }

    /** Listens and gives the fundamental frequency (Hz, 0 = nothing clear enough) about 11 times a second (YIN). */
    private class Listener(private val input: AudioDeviceInfo?, private val channel: Int, private val onFreq: (Double) -> Unit) {
        private val rate = if (input != null) 48000 else 44100
        private val window = 4096
        @Volatile private var on = false

        @SuppressLint("MissingPermission")
        private fun open(source: Int, stereo: Boolean): AudioRecord? = runCatching {
            val format = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val min = AudioRecord.getMinBufferSize(rate, format, AudioFormat.ENCODING_PCM_16BIT)
            AudioRecord(source, rate, format, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, window * 8))
        }.getOrNull()?.let { r ->
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); null } else { if (input != null) r.preferredDevice = input; r }
        }

        fun start() {
            on = true
            val main = Handler(Looper.getMainLooper())
            Thread({
                val raw = MediaRecorder.AudioSource.UNPROCESSED
                val stereo = input != null && Usb.stereo(input)
                val rec = (if (stereo) open(raw, true) ?: open(MediaRecorder.AudioSource.MIC, true) else null)
                    ?: open(raw, false) ?: open(MediaRecorder.AudioSource.MIC, false) ?: run { on = false; return@Thread }
                val voices = rec.channelCount
                val read = ShortArray(window / 2 * voices)
                val buf = ShortArray(window)
                val x = FloatArray(window)
                val hop = window / 2
                var filled = 0
                rec.startRecording()
                try {
                    while (on) {
                        val n = rec.read(read, 0, minOf(hop, window - filled) * voices).takeIf { it > 0 }?.div(voices) ?: continue
                        if (voices == 1) System.arraycopy(read, 0, buf, filled, n)
                        else for (i in 0 until n) buf[filled + i] = when (channel) {
                            1 -> read[i * voices]
                            2 -> read[i * voices + 1]
                            else -> ((read[i * voices] + read[i * voices + 1]) / 2).toShort()
                        }
                        filled += n
                        if (filled < window) continue
                        var energy = 0.0
                        for (i in 0 until window) { x[i] = buf[i] / 32768f; energy += x[i] * x[i] }
                        val f = if (Math.sqrt(energy / window) < 0.004) 0.0 else yin(x)
                        main.post { if (on) onFreq(f) }
                        System.arraycopy(buf, hop, buf, 0, window - hop)
                        filled = window - hop
                    }
                } finally {
                    runCatching { rec.stop() }
                    rec.release()
                }
            }, "airanis-tuner").start()
        }

        fun stop() { on = false }

        /** YIN (de Cheveigné and Kawahara, 2002): normalised cumulative difference, first dip under the threshold. */
        private fun yin(x: FloatArray): Double {
            val tauMin = rate / 1600
            val tauMax = minOf(rate / 28, x.size / 2)
            val half = x.size / 2
            val cmnd = FloatArray(tauMax + 1).apply { this[0] = 1f }
            var sum = 0f
            for (tau in 1..tauMax) {
                var s = 0f
                for (i in 0 until half) { val e = x[i] - x[i + tau]; s += e * e }
                sum += s
                cmnd[tau] = if (sum == 0f) 1f else s * tau / sum
            }
            var tau = tauMin
            var found = -1
            while (tau < tauMax) {
                if (cmnd[tau] < 0.12f) {
                    while (tau + 1 < tauMax && cmnd[tau + 1] < cmnd[tau]) tau++
                    found = tau; break
                }
                tau++
            }
            if (found < 1) return 0.0
            val (a, b, cc) = Triple(cmnd[found - 1], cmnd[found], cmnd[found + 1])
            val den = a + cc - 2 * b
            val fine = if (den != 0f) found + (a - cc) / (2 * den) else found.toFloat()
            return rate / fine.toDouble()
        }
    }

    /** −50 to +50 cents, the true zone (±5) in the middle. */
    private class Needle(c: Context) : View(c) {
        var cents: Double? = null
            set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(cv: Canvas) {
            val d = resources.displayMetrics.density
            val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2
            p.color = Ui.surface2(context)
            cv.drawRoundRect(RectF(0f, h * 0.35f, w, h * 0.65f), h * 0.15f, h * 0.15f, p)
            p.color = 0x5522C55E
            cv.drawRect(cx - w * 0.05f, h * 0.35f, cx + w * 0.05f, h * 0.65f, p)
            p.color = Ui.muted(context); p.strokeWidth = 1.5f * d
            for (k in -5..5) {
                val x = cx + k * w / 10.5f
                cv.drawLine(x, if (k == 0) h * 0.15f else if (k % 5 == 0) h * 0.25f else h * 0.32f, x, h * 0.35f, p)
            }
            p.textSize = 11 * d; p.textAlign = Paint.Align.CENTER
            cv.drawText("−50", cx - 5 * w / 10.5f, h * 0.95f, p)
            cv.drawText("+50", cx + 5 * w / 10.5f, h * 0.95f, p)
            val c0 = cents ?: return
            val x = cx + ((c0 / 10.0).coerceIn(-5.2, 5.2) * w / 10.5).toFloat()
            p.color = if (abs(c0) <= 5) 0xFF22C55E.toInt() else 0xFFF59E0B.toInt()
            p.strokeWidth = 4 * d
            cv.drawLine(x, h * 0.12f, x, h * 0.88f, p)
            cv.drawCircle(x, h * 0.5f, 7 * d, p)
        }
    }
}
