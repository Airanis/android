package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.AssistantSettings
import org.airanis.core.VoiceApi
import java.io.File
import java.util.Locale

/** Hears one utterance: its text ("" when nothing was said), an error, and the sound level (0..1) meanwhile. */
interface Listener {
    fun start(onResult: (String) -> Unit, onError: (String) -> Unit, onLevel: (Float) -> Unit)
    fun stop()
    fun release()

    companion object {
        fun make(c: Context, scope: CoroutineScope, engine: String): Listener =
            if (engine == AssistantSettings.SERVER) ServerListener(c, scope) else AndroidListener(c)
    }
}

/** The phone's speech recognizer (Google's, or whatever the phone has; may work offline). Main thread only.
 *  [language]: a language tag (fr, en-GB…) to hear, offline when the phone has it; blank = the phone's language. */
class AndroidListener(c: Context, private val language: String = "") : Listener {
    private val recognizer = SpeechRecognizer.createSpeechRecognizer(c)

    override fun start(onResult: (String) -> Unit, onError: (String) -> Unit, onLevel: (Float) -> Unit) {
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) =
                onResult(results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            override fun onError(error: Int) = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onResult("")
                else -> onError("recognizer $error")
            }
            override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.ifBlank { Locale.getDefault().toLanguageTag() })
            .apply { if (language.isNotBlank()) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true) })
    }

    override fun stop() = recognizer.cancel()
    override fun release() = recognizer.destroy()
}

/**
 * Records with the microphone until a pause after speech (or 30 s), then has the server transcribe it
 * (POST <harness>/voice/transcribe). Nothing said within 10 s: an empty result, and the caller listens again.
 */
class ServerListener(private val c: Context, private val scope: CoroutineScope, private val language: String = "") : Listener {
    private var recorder: MediaRecorder? = null
    private var job: Job? = null

    override fun start(onResult: (String) -> Unit, onError: (String) -> Unit, onLevel: (Float) -> Unit) {
        val file = File(c.cacheDir, "assistant-heard.m4a")
        val rec = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(16_000); setAudioEncodingBitRate(64_000)
            setOutputFile(file.path)
        }
        try { rec.prepare(); rec.start() } catch (e: Exception) { rec.release(); onError("microphone"); return }
        recorder = rec
        job = scope.launch(Dispatchers.Main) {
            val begin = System.currentTimeMillis()
            var heard = false
            var quietSince = begin
            while (isActive) {
                delay(100)
                val amp = runCatching { rec.maxAmplitude }.getOrDefault(0)
                onLevel((amp / 12_000f).coerceIn(0f, 1f))
                val now = System.currentTimeMillis()
                if (amp > THRESHOLD) { heard = true; quietSince = now }
                if (heard && now - quietSince > 1_300) break
                if (!heard && now - begin > 10_000) { finish(); onResult(""); return@launch }
                if (now - begin > 30_000) break
            }
            finish()
            val text = withContext(Dispatchers.IO) { runCatching { VoiceApi.transcribe(file, language) } }
            text.onSuccess(onResult).onFailure { onError("server") }
        }
    }

    private fun finish() {
        recorder?.let { runCatching { it.stop() }; it.release() }
        recorder = null
    }

    override fun stop() { job?.cancel(); finish() }
    override fun release() = stop()

    private companion object { const val THRESHOLD = 2_500 }
}

/** Says a text, then calls onDone (also after a failure, so the conversation goes on); [onStart] when the sound begins. */
interface Speaker {
    fun speak(text: String, onDone: () -> Unit) = speak(text, {}, onDone)
    fun speak(text: String, onStart: () -> Unit, onDone: () -> Unit)
    fun stop()
    fun release()

    companion object {
        fun make(c: Context, scope: CoroutineScope, s: AssistantSettings): Speaker =
            if (s.tts == AssistantSettings.SERVER) ServerSpeaker(c, scope, s.voice, s.rate) else AndroidSpeaker(c, s.voice, s.rate)
    }
}

/** The phone's text-to-speech; [voiceName] is one of its voices (blank = the default for the language). [language]:
 *  a language tag to speak (its default voice then); blank = the phone's language. */
class AndroidSpeaker(c: Context, private val voiceName: String, private val rate: Float, private val language: String = "") : Speaker {
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var waiting: Triple<String, () -> Unit, () -> Unit>? = null
    private val done = mutableMapOf<String, () -> Unit>()
    private val started = mutableMapOf<String, () -> Unit>()
    private val tts: TextToSpeech = TextToSpeech(c.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) setUp()
        waiting?.let { (t, s, d) -> waiting = null; if (ready) speak(t, s, d) else main.post(d) }
    }

    private fun setUp() {
        tts.language = if (language.isNotBlank()) Locale.forLanguageTag(language) else Locale.getDefault()
        if (voiceName.isNotBlank() && language.isBlank()) runCatching { tts.voices?.firstOrNull { it.name == voiceName }?.let { tts.voice = it } }
        tts.setSpeechRate(rate)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) { started.remove(utteranceId)?.let { main.post(it) } }
            override fun onDone(utteranceId: String) { done.remove(utteranceId)?.let { main.post(it) } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { done.remove(utteranceId)?.let { main.post(it) } }
        })
    }

    override fun speak(text: String, onStart: () -> Unit, onDone: () -> Unit) {
        if (!ready) { waiting = Triple(text, onStart, onDone); return }
        val id = "a${System.nanoTime()}"
        done[id] = onDone
        started[id] = onStart
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) done.remove(id)?.let { main.post(it) }
    }

    override fun stop() { tts.stop(); done.clear(); started.clear() }
    override fun release() { tts.stop(); tts.shutdown() }

    companion object {
        /** The phone's voices for the current language (name, label), to choose one in the settings. */
        fun voices(c: Context, onVoices: (List<Pair<String, String>>) -> Unit) {
            var engine: TextToSpeech? = null
            engine = TextToSpeech(c.applicationContext) { status ->
                val e = engine ?: return@TextToSpeech
                val lang = Locale.getDefault().language
                val list = if (status != TextToSpeech.SUCCESS) emptyList() else runCatching { e.voices.orEmpty() }.getOrDefault(emptySet())
                    .filter { it.locale.language == lang && !it.features.orEmpty().contains("notInstalled") }
                    .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
                    .map { it.name to "${it.locale.getDisplayCountry().ifBlank { it.locale.displayLanguage }} · ${it.name}" }
                e.shutdown()
                Handler(Looper.getMainLooper()).post { onVoices(list) }
            }
        }
    }
}

/** The server's text-to-speech (POST <harness>/voice/speak), played here. */
class ServerSpeaker(private val c: Context, private val scope: CoroutineScope, private val voice: String, private val rate: Float,
                    private val language: String = "") : Speaker {
    private var player: MediaPlayer? = null
    private var job: Job? = null

    override fun speak(text: String, onStart: () -> Unit, onDone: () -> Unit) {
        stop()
        job = scope.launch(Dispatchers.Main) {
            val file = File(c.cacheDir, "assistant-said")
            val ok = withContext(Dispatchers.IO) { runCatching { VoiceApi.speak(text, voice, rate, file, language) }.getOrDefault(false) }
            if (!ok) { onDone(); return@launch }
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setDataSource(file.path)
                setOnCompletionListener { release(); player = null; onDone() }
                setOnErrorListener { _, _, _ -> release(); player = null; onDone(); true }
                runCatching { prepare(); start(); onStart() }.onFailure { release(); player = null; onDone() }
            }
        }
    }

    override fun stop() { job?.cancel(); player?.let { runCatching { it.stop() }; it.release() }; player = null }
    override fun release() = stop()
}
