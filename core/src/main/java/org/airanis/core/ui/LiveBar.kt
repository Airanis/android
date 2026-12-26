package org.airanis.core.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.projection.MediaProjectionManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.airanis.core.Live
import org.airanis.core.Moments
import org.airanis.core.R
import org.airanis.core.ScreenService
import java.util.concurrent.Executors

/**
 * What the person shows the voice assistant, and the bar that says so as long as it lasts, with Stop. Made in onCreate
 * (it asks for permissions). The pictures stay in memory ([Moments]); leaving the screen stops the camera.
 */
class LiveBar(private val host: AppCompatActivity) {
    /** "", [Live.CAMERA] or [Live.SCREEN]. */
    var kind = ""
        private set
    var onChange: () -> Unit = {}
    private val moments = Moments()
    private val work = Executors.newSingleThreadExecutor()
    private var camera: ProcessCameraProvider? = null
    private var front = false
    private val preview = PreviewView(host).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        contentDescription = host.getString(R.string.airanis_live_camera)
    }
    private val label: TextView = Ui.text(host, "", Ui.T.BODY)
    private val turn = Ui.chip(host, host.getString(R.string.airanis_live_turn), false) { front = !front; moments.clear(); bind() }
    val view: LinearLayout = Ui.row(host).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER_VERTICAL
        val p = Ui.dp(host, 12); setPadding(p, p, p, p)
        background = Ui.round(Ui.surface(host), 16f, host, Ui.danger(host))
        addView(preview, LinearLayout.LayoutParams(Ui.dp(host, 96), Ui.dp(host, 128)).apply { marginEnd = p })
        addView(Ui.column(host).apply {
            addView(label, Ui.lp())
            addView(Ui.button(host, host.getString(R.string.airanis_live_stop)) { stop() }, Ui.lp().apply { topMargin = Ui.dp(host, 8) })
            addView(turn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(host, 8) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private val askCamera = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) showCamera() else say(R.string.airanis_live_camera_refused) }
    private val askScreen = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) ScreenService.start(host, r.resultCode, data) else say(R.string.airanis_live_screen_refused)
    }
    private val askMic = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) shareScreen() }

    init {
        ScreenService.onChange = { set(if (ScreenService.on) Live.SCREEN else "") }
        if (ScreenService.on) set(Live.SCREEN)
    }

    private fun say(text: Int) = Notice.makeText(host, text, Toast.LENGTH_LONG).show()

    /** The eye: camera or screen, or stop when something is shown. */
    fun choose() {
        if (kind.isNotEmpty()) { stop(); return }
        Live.refusal(host)?.let { Popup(host).setTitle(R.string.airanis_live).setMessage(it).setPositiveButton(android.R.string.ok, null).show(); return }
        Popup(host).setTitle(R.string.airanis_live).setMessage(R.string.airanis_live_hint)
            .setPositiveButton(R.string.airanis_live_camera) { _, _ ->
                if (ContextCompat.checkSelfPermission(host, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showCamera() else askCamera.launch(Manifest.permission.CAMERA)
            }
            .setNegativeButton(R.string.airanis_live_screen) { _, _ -> shareScreen() }
            .setNeutralButton(android.R.string.cancel, null).show()
    }

    private fun shareScreen() {
        if (ContextCompat.checkSelfPermission(host, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askMic.launch(Manifest.permission.RECORD_AUDIO); return }
        askScreen.launch(host.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    private fun showCamera() {
        val f = ProcessCameraProvider.getInstance(host)
        f.addListener({
            runCatching { camera = f.get() }.onFailure { say(R.string.airanis_live_camera_refused); return@addListener }
            if (host.isFinishing || !host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@addListener
            if (bind()) set(Live.CAMERA)
        }, ContextCompat.getMainExecutor(host))
    }

    private fun bind(): Boolean = runCatching {
        val c = camera ?: return false
        c.unbindAll()
        var last = 0L
        val eyes = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
        eyes.setAnalyzer(work) { i ->
            i.use {
                val now = SystemClock.elapsedRealtime()
                if (now - last < Moments.EVERY_MS) return@use
                last = now
                val b = i.toBitmap()
                val angle = i.imageInfo.rotationDegrees
                val up = if (angle == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(angle.toFloat()) }, true)
                val (look, jpeg) = Moments.of(up, SIDE)
                moments.add(now, look, jpeg)
            }
        }
        val seen = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
        c.bindToLifecycle(host, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, seen, eyes)
        true
    }.getOrElse { say(R.string.airanis_live_camera_refused); stop(); false }

    /** The last moments, for the question just asked. */
    fun pictures(): List<String> = when (kind) { Live.CAMERA -> moments.last(); Live.SCREEN -> ScreenService.moments.last(); else -> emptyList() }

    fun stop() {
        camera?.unbindAll()
        moments.clear()
        if (kind == Live.SCREEN) ScreenService.stop(host) else set("")
    }

    /** The screen of the assistant is left. */
    fun away() { if (kind == Live.CAMERA) stop() }

    fun release() { ScreenService.onChange = null; work.shutdown() }

    private fun set(k: String) {
        if (kind == k) return
        kind = k
        view.visibility = if (k.isEmpty()) View.GONE else View.VISIBLE
        preview.visibility = if (k == Live.CAMERA) View.VISIBLE else View.GONE
        turn.visibility = preview.visibility
        if (k.isNotEmpty()) {
            label.text = host.getString(if (k == Live.CAMERA) R.string.airanis_live_camera_on else R.string.airanis_live_screen_on)
            view.announceForAccessibility(label.text)
        }
        onChange()
    }

    private companion object { const val SIDE = 768 }
}
