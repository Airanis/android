package org.airanis.core

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.airanis.core.ui.AssistantActivity
import org.airanis.core.ui.ServerListener

/**
 * The phone's assistant: chosen in Android's settings (Default apps › Digital assistant app), the voice assistant
 * opens with a long press on the power or home button, or the corner gesture. The session has no window of its own:
 * it opens [AssistantActivity] over the current app. Nothing of the screen is read.
 *
 * Android requires an assistant to bring a speech recognition service too, which then serves the other apps:
 * [AssistRecognitionService] uses the server (when the assistant's recognition is set to the server) or hands the
 * request to the phone's other recognizer, so dictation keeps working as before.
 */
class AssistInteractionService : VoiceInteractionService()

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

class AssistSession(context: Context) : VoiceInteractionSession(context) {
    override fun onCreate() {
        super.onCreate()
        setUiEnabled(false)                 // else a transparent window stays on top and takes the touches
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.setEmpty()
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        startAssistantActivity(Intent(context, AssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra(WakeService.EXTRA_LISTEN, true))
    }
}

class AssistRecognitionService : RecognitionService() {
    private var scope: CoroutineScope? = null
    private var server: ServerListener? = null
    private var other: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onStartListening(intent: Intent, listener: Callback) {
        stopAll()
        if (AssistantSettings(this).stt == AssistantSettings.SERVER && Auth(this).isSignedIn) viaServer(listener)
        else viaOther(intent, listener)
    }

    private fun viaServer(cb: Callback) {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
        val l = ServerListener(this, s).also { server = it }
        runCatching { cb.readyForSpeech(Bundle()) }
        l.start(onResult = { text ->
            runCatching {
                if (text.isBlank()) cb.error(SpeechRecognizer.ERROR_NO_MATCH)
                else cb.results(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) })
            }
        }, onError = { runCatching { cb.error(SpeechRecognizer.ERROR_SERVER) } },
            onLevel = { v -> runCatching { cb.rmsChanged(v * 12f - 2f) } })
    }

    /** The phone's other recognition service (not this one), with every callback passed on. */
    private fun viaOther(intent: Intent, cb: Callback) {
        val mine = ComponentName(this, AssistRecognitionService::class.java)
        val target = packageManager.queryIntentServices(Intent(SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }.firstOrNull { it != mine }
        if (target == null) { runCatching { cb.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }; return }
        main.post {
            val r = SpeechRecognizer.createSpeechRecognizer(this, target).also { other = it }
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { runCatching { cb.readyForSpeech(params ?: Bundle()) } }
                override fun onBeginningOfSpeech() { runCatching { cb.beginningOfSpeech() } }
                override fun onRmsChanged(rmsdB: Float) { runCatching { cb.rmsChanged(rmsdB) } }
                override fun onBufferReceived(buffer: ByteArray?) { buffer?.let { runCatching { cb.bufferReceived(it) } } }
                override fun onEndOfSpeech() { runCatching { cb.endOfSpeech() } }
                override fun onError(error: Int) { runCatching { cb.error(error) } }
                override fun onResults(results: Bundle?) { runCatching { cb.results(results ?: Bundle()) } }
                override fun onPartialResults(partialResults: Bundle?) { partialResults?.let { runCatching { cb.partialResults(it) } } }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(intent)
        }
    }

    override fun onStopListening(listener: Callback) {
        // The server listener ends by itself after a pause and then sends what it heard.
        if (server == null) main.post { other?.stopListening() }
    }

    override fun onCancel(listener: Callback) = stopAll()

    private fun stopAll() {
        server?.release(); server = null
        scope?.cancel(); scope = null
        main.post { other?.destroy(); other = null }
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }
}

/** Is this app the phone's assistant, and where to choose it. */
object PhoneAssistant {
    fun isDefault(c: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    else Settings.Secure.getString(c.contentResolver, "assistant")?.startsWith(c.packageName) == true

    /** Android's page of default apps (the assistant cannot be requested by the app itself). */
    fun openSettings(c: Context) {
        val tries = listOf(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        for (i in tries) if (runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}
