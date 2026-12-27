package org.airanis.core.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Capture
import org.airanis.core.CaptureService
import org.airanis.core.CaptureStore
import org.airanis.core.ChatOptions
import org.airanis.core.Files
import org.airanis.core.HarnessApi
import org.airanis.core.LibraryStore
import org.airanis.core.Message
import org.airanis.core.R
import org.airanis.core.Vault
import org.airanis.core.VoiceApi
import java.io.File

/**
 * The library's Captures tab: sounds recorded with the microphone (the screen may be locked), audio files and the
 * sound of videos; the server transcribes them, the assistant summarises them; then a chat, the library, the vault,
 * another app.
 */
class CapturesActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { CaptureStore(this) }
    private val busy = mutableSetOf<String>()
    private var shown: String? = null                  // a capture's page, or the list
    private val changed: () -> Unit = { runOnUiThread { render() } }

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startRecording() }
    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> import(u, false) } }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> import(u, true) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@CapturesActivity, getString(R.string.airanis_library)), Ui.lp())
            addView(libraryTabs(this@CapturesActivity, "captures") { sync(asked = true) }, Ui.lp())
        })
    }

    override fun onResume() {
        super.onResume()
        CaptureService.listeners += changed
        render()
        sync()
    }

    private fun sync(asked: Boolean = false) {
        lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching { store.sync() }
            withContext(Dispatchers.Main) { render(); if (asked && done.isFailure) refreshFailed(this@CapturesActivity) }
        }
    }

    override fun onPause() { CaptureService.listeners -= changed; super.onPause() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (shown != null) { shown = null; render() } else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun toast(res: Int, vararg args: Any) = Notice.makeText(this, getString(res, *args), Toast.LENGTH_LONG).show()

    private fun clock(ms: Long): String = DateUtils.formatElapsedTime(ms / 1000)

    private fun render() {
        page.removeAllViews()
        val c = shown?.let { store.capture(it) }
        if (c != null) detail(c) else list()
    }

    // ---- the list ----------------------------------------------------------------------------------------------

    private fun list() {
        val c = this
        val recording = CaptureService.current
        page.addView(Ui.text(c, getString(R.string.airanis_captures_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 6))
        })
        page.addView(Ui.group(c,
            if (recording != null) Ui.listRow(c, getString(R.string.airanis_capture_stop), getString(R.string.airanis_capture_recording_hint), Ui.danger(c)) {
                CaptureService.stop(c)
            } else Ui.listRow(c, getString(R.string.airanis_capture_record), getString(R.string.airanis_capture_record_hint)) {
                confirmRecording()
            },
            Ui.listRow(c, getString(R.string.airanis_capture_import_audio)) { pickAudio.launch(arrayOf("audio/*")) },
            Ui.listRow(c, getString(R.string.airanis_capture_import_video)) { pickVideo.launch(arrayOf("video/*")) }), Ui.lp())
        val all = store.list()
        if (all.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_captures_none))), Ui.lp().apply { topMargin = Ui.dp(c, 12) }); return }
        page.addView(Ui.section(c, getString(R.string.airanis_captures)))
        page.addView(Ui.group(c, *all.map { k ->
            val state = when {
                k.id in busy -> getString(R.string.airanis_capture_working)
                k.summary.isNotBlank() -> getString(R.string.airanis_capture_summarised)
                k.transcript.isNotBlank() -> getString(R.string.airanis_capture_transcribed)
                else -> ""
            }
            Ui.listRow(c, k.title, listOf(clock(k.durationMs), DateUtils.getRelativeTimeSpanString(k.createdAt).toString(), state)
                .filter { it.isNotBlank() }.joinToString(" · ")) { shown = k.id; render() }
        }.toTypedArray()), Ui.lp())
    }

    /** A visible acknowledgement on every recording: the phone must not make it easy to record a meeting silently. */
    private fun confirmRecording() = AlertDialog.Builder(this)
        .setTitle(R.string.airanis_capture_consent_title)
        .setMessage(R.string.airanis_capture_consent_message)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.airanis_capture_consent_confirm) { _, _ ->
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
            else askMic.launch(Manifest.permission.RECORD_AUDIO)
        }.show()

    private fun startRecording() = CaptureService.start(this)

    private fun import(uri: Uri, video: Boolean) {
        val name = runCatching { Files.read(this, uri).name }.getOrNull()?.substringBeforeLast('.') ?: getString(R.string.airanis_captures)
        lifecycleScope.launch(Dispatchers.IO) {
            val made = runCatching { store.import(uri, video, name) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (made == null) toast(if (video) R.string.airanis_capture_no_sound else R.string.airanis_unavailable)
                else { shown = made.id; render() }
            }
        }
    }

    // ---- one capture -------------------------------------------------------------------------------------------

    private fun detail(k: Capture) {
        val c = this
        page.addView(Ui.text(c, k.title, Ui.T.HEADLINE).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 2)) })
        page.addView(Ui.text(c, listOf(clock(k.durationMs), DateUtils.getRelativeTimeSpanString(k.createdAt).toString()).joinToString(" · "),
            Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
        val working = k.id in busy
        page.addView(Ui.group(c, *listOfNotNull(
            Ui.listRow(c, getString(R.string.airanis_capture_listen)) { listen(k) },
            Ui.listRow(c, getString(if (k.transcript.isBlank()) R.string.airanis_capture_transcribe else R.string.airanis_capture_transcribe_again),
                if (working) getString(R.string.airanis_capture_working) else "") { if (!working) work(k, "transcribe") },
            if (k.transcript.isBlank()) null else Ui.listRow(c, getString(R.string.airanis_capture_summarise)) { if (!working) work(k, "summary") },
            if (k.transcript.isBlank()) null else Ui.listRow(c, getString(R.string.airanis_capture_to_chat)) { toChat(k) },
            if (k.transcript.isBlank()) null else Ui.listRow(c, getString(R.string.airanis_add_to_library)) { toLibrary(k) },
            Ui.listRow(c, getString(R.string.airanis_share)) { share(k) },
            Ui.listRow(c, getString(R.string.airanis_to_vault)) { toVault(k) },
            Ui.listRow(c, getString(R.string.airanis_rename)) { rename(k) },
            Ui.listRow(c, getString(R.string.airanis_delete), color = Ui.danger(c)) { delete(k) }).toTypedArray()), Ui.lp())
        if (k.summary.isNotBlank()) {
            page.addView(Ui.section(c, getString(R.string.airanis_capture_summary)))
            page.addView(Ui.group(c, Ui.text(c, k.summary).apply { setTextIsSelectable(true); setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12)) }), Ui.lp())
        }
        if (k.transcript.isNotBlank()) {
            page.addView(Ui.section(c, getString(R.string.airanis_capture_transcript)))
            page.addView(Ui.group(c, Ui.text(c, k.transcript).apply { setTextIsSelectable(true); setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12)) }), Ui.lp())
        }
    }

    /** Transcription by the server (harness [voice]), summary by the assistant (a temporary request). */
    private fun work(k: Capture, what: String) {
        busy += k.id; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                when (what) {
                    "transcribe" -> {
                        val file = store.sound(k)
                        runCatching { store.upload(k) }
                        val text = VoiceApi.transcribe(file)
                        store.save((store.capture(k.id) ?: k).copy(transcript = text))
                    }
                    else -> {
                        val out = StringBuilder()
                        var failed: String? = null
                        val options = ChatOptions.load(this@CapturesActivity).copy(tools = emptySet(), temporary = true, think = false)
                        HarnessApi.chat(listOf(Message("user", k.transcript.take(60_000))), options, emptyList(),
                            getString(R.string.airanis_capture_summary_prompt), onCall = {}) { e ->
                            when (e) {
                                is HarnessApi.Event.Text -> out.append(e.text)
                                is HarnessApi.Event.Failed -> failed = e.message
                                else -> Unit
                            }
                        }
                        check(failed == null && out.isNotBlank()) { failed ?: "empty" }
                        store.save((store.capture(k.id) ?: k).copy(summary = out.toString().trim()))
                    }
                }
            }
            withContext(Dispatchers.Main) {
                busy -= k.id
                result.exceptionOrNull()?.let { toast(R.string.airanis_capture_failed, it.message ?: it.javaClass.simpleName) }
                render()
                launch(Dispatchers.IO) { runCatching { store.sync() } }
            }
        }
    }

    private fun withSound(k: Capture, then: (File) -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            val f = runCatching { store.sound(k) }.getOrNull()
            withContext(Dispatchers.Main) { if (f == null) toast(R.string.airanis_unavailable) else then(f) }
        }
    }

    private fun uriOf(f: File): Uri {
        val named = File(File(cacheDir, "airanis-captures").apply { mkdirs() }, "${safeName(currentTitle)}.m4a").apply { f.copyTo(this, true) }
        return FileProvider.getUriForFile(this, "$packageName.airanis.files", named)
    }

    private var currentTitle = ""
    private fun safeName(s: String) = s.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifBlank { "capture" }

    private fun listen(k: Capture) = withSound(k) { f ->
        currentTitle = k.title
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(f), "audio/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { toast(R.string.airanis_no_viewer) }
    }

    private fun share(k: Capture) = withSound(k) { f ->
        currentTitle = k.title
        val text = listOf(k.title, k.summary, k.transcript).filter { it.isNotBlank() }.joinToString("\n\n")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uriOf(f))
            .putExtra(Intent.EXTRA_SUBJECT, k.title).putExtra(Intent.EXTRA_TEXT, text).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            getString(R.string.airanis_share)))
    }

    /** The sound, and its transcript as a text file, in the vault (works with the vault closed). */
    private fun toVault(k: Capture) = withSound(k) { f ->
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                Vault.add(Files.Picked("${safeName(k.title)}.m4a", "audio/mp4", f.readBytes()), "capture")
                if (k.transcript.isNotBlank()) Vault.add(Files.Picked("${safeName(k.title)}.md", "text/markdown",
                    listOf("# ${k.title}", k.summary, k.transcript).filter { it.isNotBlank() }.joinToString("\n\n").toByteArray()), "capture")
            }.isSuccess
            withContext(Dispatchers.Main) { toast(if (ok) R.string.airanis_sent_to_vault else R.string.airanis_unavailable) }
        }
    }

    /** The transcript as a library document: the assistant reads it in every conversation outside projects. */
    private fun toLibrary(k: Capture) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                val f = File(File(cacheDir, "airanis-captures").apply { mkdirs() }, "${safeName(k.title)}.md")
                f.writeText(listOf("# ${k.title}", k.summary, k.transcript).filter { it.isNotBlank() }.joinToString("\n\n"))
                LibraryStore(this@CapturesActivity).add(Uri.fromFile(f), null, Airanis.config.documentsMemory)
            }.isSuccess
            withContext(Dispatchers.Main) { toast(if (ok) R.string.airanis_capture_in_library else R.string.airanis_unavailable) }
        }
    }

    /** A new chat with the summary and the transcript in the message field. */
    private fun toChat(k: Capture) {
        val text = getString(R.string.airanis_capture_chat_intro, k.title, clock(k.durationMs)) +
            (if (k.summary.isNotBlank()) "\n\n" + getString(R.string.airanis_capture_summary) + " :\n" + k.summary else "") +
            "\n\n" + getString(R.string.airanis_capture_transcript) + " :\n" + k.transcript.take(40_000)
        ChatActivity.write(this, text)
    }

    private fun rename(k: Capture) {
        val field = Ui.field(this, getString(R.string.airanis_rename), k.title)
        Popup(this).setTitle(R.string.airanis_rename).setView(Ui.column(this).apply {
            setPadding(Ui.dp(this@CapturesActivity, 20), Ui.dp(this@CapturesActivity, 8), Ui.dp(this@CapturesActivity, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val t = field.text.toString().trim()
            if (t.isNotEmpty()) { store.save(k.copy(title = t)); render(); lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } } }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun delete(k: Capture) {
        Popup(this, danger = true).setMessage(R.string.airanis_capture_delete_confirm)
            .setPositiveButton(R.string.airanis_delete) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    store.remove(k); runCatching { store.sync() }
                    withContext(Dispatchers.Main) { shown = null; render() }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        fun open(a: android.app.Activity) = a.startActivity(Intent(a, CapturesActivity::class.java))
    }
}
