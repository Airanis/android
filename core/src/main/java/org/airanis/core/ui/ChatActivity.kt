package org.airanis.core.ui

import android.content.ClipData
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.ImageSpan
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import org.airanis.core.ChatMedia
import org.airanis.core.ConversationFiles
import org.airanis.core.Airanis
import org.airanis.core.chatMemories
import org.airanis.core.AgentApi
import org.airanis.core.Auth
import org.airanis.core.AssistantSettings
import org.airanis.core.MessageStore
import org.airanis.core.ChatOptions
import org.airanis.core.Commands
import org.airanis.core.Shortcuts
import org.airanis.core.Mentions
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.Menus
import org.airanis.core.HomePins
import org.airanis.core.ProjectStore
import org.airanis.core.Updates
import org.airanis.core.Message
import org.airanis.core.MiniApp
import org.airanis.core.R
import org.airanis.core.Sharing
import org.airanis.core.StoreApi
import java.io.ByteArrayOutputStream
import org.json.JSONObject

/**
 * The chat: a home page (logo, app name, welcome message) that flips to the mini-app grid when the logo is
 * touched, the conversation, the composer, the chat options sheet, and the list of conversations in a drawer.
 */
open class ChatActivity : AppCompatActivity(), MediaPages {
    private lateinit var drawer: DrawerLayout
    private lateinit var drawerList: LinearLayout
    private lateinit var title: TextView
    private lateinit var home: FrameLayout
    private lateinit var topBar: View
    private lateinit var chatActions: View            // the buttons a mini-app puts at the head of its chats
    private lateinit var chatActionsRow: LinearLayout
    private var temporaryAction = -1                 // index of the temporary chat's button in the top bar
    private var chatAppAction = -1                   // index of the button of the app attached to this chat
    private var eraseAction = -1                     // index of the flame (erase this chat completely) in the top bar
    private lateinit var homeFace: LinearLayout
    private lateinit var gridFace: LinearLayout
    private lateinit var grid: GridLayout
    private lateinit var importMiniApp: View
    private val pickMiniApp = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) MiniAppImport.choose(this, uri) { refreshGrid() }
    }
    private lateinit var list: RecyclerView
    private lateinit var input: EditText
    private lateinit var send: ImageView
    private lateinit var attachments: TextView
    private lateinit var plus: View
    private lateinit var drawerFooter: LinearLayout
    private lateinit var syncPill: View
    private lateinit var pinsBar: LinearLayout
    private lateinit var pinsHandle: View
    private lateinit var composerBox: View
    private var pinsOpen = false          // the pinned entries are hidden under the composer until swiped up
    private var hasPins = false
    private var swipeStartY = -1f
    private var swipeStartX = 0f
    private var swipeDone = false
    private val pins by lazy { HomePins(this) }
    private val adapter = MessageAdapter(::messageMenu, onCopy = { copyMessage(it) }, onRegenerate = { regenerate(it) }, onSent = { showSent(it) }, onVersion = { p, s -> showVersion(p, s) },
        onOpen = { openCreation(it) }, thumbnail = { k, view -> thumbnail(k, view) }, onPlay = { play(it) },
        onKeep = { keepCreation(it) }, onMedia = { openMedia(it) }, onDocument = { MediaViewer.openIn(this, "sent:$it:0") }, onChoose = { keepOfSeries(it) },
        onPrompt = { input.setText(it); input.setSelection(it.length); input.requestFocus() })
    private val thumbs = android.util.LruCache<String, android.graphics.Bitmap>(24)
    private var editingIndex: Int? = null           // a message of the user being corrected (sent in its place)
    private lateinit var editBar: TextView
    private lateinit var contextBar: TextView
    private val store by lazy { ConversationStore(this) }
    private val projects by lazy { ProjectStore(this) }

    private var conversation = Conversation()
    private var options = ChatOptions()
    private var pendingImages = listOf<String>()
    private var pendingPhotos = 0                     // photos among pendingImages (the rest are pages of PDFs)
    private var pendingFiles = listOf<String>()       // names shown in the composer and under the message
    private var pendingDocuments = listOf<String>()   // <document> blocks sent to the model
    private var pendingRaw = listOf<Pair<String, ByteArray>>()
    /** Pictures and videos attached: shown in the composer, then kept on the phone with the message (ChatMedia). */
    /** [image]: a photo, as it is in pendingImages. */
    private class PendingMedia(val name: String, val bytes: ByteArray, val thumb: android.graphics.Bitmap?, val image: String = "")
    private var pendingZone: Highlighted? = null
    private var pendingMedia = listOf<PendingMedia>()
    private lateinit var mediaStrip: LinearLayout
    private lateinit var mediaScroll: View
    private lateinit var namesRow: LinearLayout
    private lateinit var namesScroll: View
    private lateinit var inviteLine: TextView
    private var researchNext = false                  // the next question gets a deep research (sourced report)   // Office files, kept with the conversation (ConversationFiles)
    private var call: Call? = null
    private var job: Job? = null
    private var gridShown = false
    private var flipping = false

    private var cameraFile: java.io.File? = null

    /** Phone actions the assistant asks for (a timer, the flashlight, a call made ready…). */
    private val device = org.airanis.core.DeviceRunner(this)

    /** A tool asked for a barcode or a picture: once the answer is written, the scanner or the camera opens. */
    private var asked: HarnessApi.Event.Ask? = null
    private var askedPhoto = false                    // the next photo goes at once, as the answer to the tool
    private val scanner = org.airanis.core.BarcodeScanner(this) { code ->
        if (askedCode) { askedCode = false; sendMessage(getString(R.string.airanis_scanned_code, code)) }
        else { input.append((if (input.text.isNotEmpty()) " " else "") + code); input.setSelection(input.text.length) }
    }
    private var askedCode = false
    private val locationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        org.airanis.core.UserLocation.refresh(this)
    }
    private val position = org.airanis.core.PositionFinder(this) { l ->
        sendMessage(if (l == null) getString(R.string.airanis_position_unavailable)
            else getString(R.string.airanis_position_sent, "%.5f".format(java.util.Locale.ROOT, l.latitude),
                "%.5f".format(java.util.Locale.ROOT, l.longitude), l.accuracy.toInt()))
    }

    private fun deviceAsked(a: HarnessApi.Event.Ask) {
        when (a.kind) {
            "barcode" -> { askedCode = true; scanner.scan(a.prompt.ifBlank { getString(R.string.airanis_scan_hint) }) }
            "photo" -> { askedPhoto = true; choosePhoto() }
            "location" -> position.find()
        }
    }

    /** Android's own choice: take a photo with the camera, or pick an image (gallery, files, drive…). */
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val shot = cameraFile?.takeIf { it.length() > 0 }
        val uri = r.data?.data ?: shot?.let { Uri.fromFile(it) }
        if (r.resultCode != RESULT_OK || uri == null) { cameraFile?.delete(); return@registerForActivityResult }
        attachImage(uri) { cameraFile?.delete() }
    }

    private fun choosePhoto() {
        val file = java.io.File(java.io.File(cacheDir, "airanis-camera").apply { mkdirs() }, "photo-${System.currentTimeMillis()}.jpg")
        cameraFile = file
        val out = FileProvider.getUriForFile(this, "$packageName.airanis.files", file)
        val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, out)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("", out) }
        val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        val chooser = Intent.createChooser(pick, getString(R.string.airanis_photo_from))
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, if (camera.resolveActivity(packageManager) != null) arrayOf(camera) else emptyArray())
        runCatching { pickPhoto.launch(chooser) }.onFailure { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }

    /** A picture and the part of it that was highlighted: with the message being written, which says what should change
     *  there. One at a time; [instead]: the photo waiting that it replaces. */
    private fun attachPart(h: Highlighted, instead: PendingMedia? = null) {
        for (old in listOfNotNull(pendingZone?.image, instead?.image)) {
            if (old !in pendingImages) continue
            pendingImages = pendingImages - old; pendingPhotos--; pendingMedia = pendingMedia.filter { it.image != old }
        }
        pendingZone = h
        pendingImages = pendingImages + h.image; pendingPhotos++
        pendingMedia = pendingMedia + PendingMedia("photo.jpg", Base64.decode(h.image, Base64.NO_WRAP), thumbOf(h.thumb), h.image)
        renderAttachments()
        input.requestFocus()
        input.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(input, 0) }
    }

    /** Decodes an image the right way up (camera photos carry their rotation in EXIF). */
    private fun decodeUpright(uri: Uri): android.graphics.Bitmap? {
        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
        val degrees = runCatching {
            contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull().let { when (it) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f } }
        if (degrees == 0f) return bitmap
        return android.graphics.Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, android.graphics.Matrix().apply { postRotate(degrees) }, true)
    }

    private fun attachImage(uri: Uri, then: () -> Unit = {}) {
        lifecycleScope.launch(Dispatchers.IO) {
            val bmp = runCatching { decodeUpright(uri) }.getOrNull()
            val image = bmp?.let { runCatching { encodeImage(it) }.getOrNull() }
            val media = image?.let { PendingMedia("photo.jpg", Base64.decode(it, Base64.NO_WRAP), thumbOf(bmp), it) }
            then()
            withContext(Dispatchers.Main) {
                if (image == null) toast(R.string.airanis_image_failed)
                else { pendingImages = pendingImages + image; pendingPhotos++; pendingMedia = pendingMedia + media!!; renderAttachments() }
                if (image != null && askedPhoto) { askedPhoto = false; sendMessage(written().ifEmpty { getString(R.string.airanis_photo_sent) }) }
            }
        }
    }

    /** The canvas sends a changed block back: it goes into the message field (CanvasActivity). */
    private val canvas = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringExtra("text")
        if (r.resultCode == RESULT_OK && !text.isNullOrBlank()) { input.setText(text); input.setSelection(0); input.requestFocus() }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@registerForActivityResult
        attachImage(uri)
    }

    /** The composer's Photos: take a photo, film a video, Android's photo picker, or the files (pictures and videos). */
    private fun chooseMedia() {
        Sheet.show(this, getString(R.string.airanis_photos), listOf(
            Sheet.item(getString(R.string.airanis_take_photo), R.drawable.airanis_ic_camera) { capture(video = false) },
            Sheet.item(getString(R.string.airanis_take_video), R.drawable.airanis_ic_video) { capture(video = true) },
            Sheet.item(getString(R.string.airanis_gallery), R.drawable.airanis_ic_image) {
                pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
            Sheet.item(getString(R.string.airanis_files), R.drawable.airanis_ic_file) { pickMediaFile.launch(arrayOf("image/*", "video/*", "audio/*")) },
        ))
    }

    /** The camera, for a photo or a video (20 MB at most: what the tools take), written in the app's cache. */
    private fun capture(video: Boolean) {
        val file = java.io.File(java.io.File(cacheDir, "airanis-camera").apply { mkdirs() },
            (if (video) "video-" else "photo-") + System.currentTimeMillis() + (if (video) ".mp4" else ".jpg"))
        cameraFile = file
        val out = FileProvider.getUriForFile(this, "$packageName.airanis.files", file)
        val i = Intent(if (video) MediaStore.ACTION_VIDEO_CAPTURE else MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, out)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("", out); if (video) putExtra(MediaStore.EXTRA_SIZE_LIMIT, ConversationFiles.MAX_BYTES) }
        runCatching { captured.launch(i) }.onFailure { toast(R.string.airanis_no_camera) }
    }

    private val captured = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val f = cameraFile?.takeIf { it.length() > 0 }
        if (r.resultCode != RESULT_OK || f == null) { cameraFile?.delete(); return@registerForActivityResult }
        if (ChatMedia.isVideo(f.name)) attachFile(Uri.fromFile(f)) { f.delete() } else attachImage(Uri.fromFile(f)) { f.delete() }
    }

    /** Android's photo picker, pictures and videos (several at once). */
    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach(::attachMedia)
    }

    private val pickMediaFile = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach(::attachMedia)
    }

    private fun attachMedia(uri: Uri) {
        if (contentResolver.getType(uri).orEmpty().startsWith("image/")) attachImage(uri) else attachFile(uri)
    }

    /** A small copy for the composer (the picture itself, or a frame of a video). */
    private fun thumbOf(bmp: android.graphics.Bitmap?): android.graphics.Bitmap? = bmp?.let {
        val scale = Ui.dp(this, 128).toFloat() / maxOf(it.width, it.height)
        if (scale >= 1f) it else android.graphics.Bitmap.createScaledBitmap(it, (it.width * scale).toInt().coerceAtLeast(1), (it.height * scale).toInt().coerceAtLeast(1), true)
    }

    /** Any files, several at once: pictures as pictures, text-like files as text, a PDF as images of its first
     *  pages (read by the model), sounds, videos and Office documents whole for the tools. */
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.take(10).forEach(::attachMedia)
    }

    /** Files of the library, the creations or the vault: copies in the cache, deleted once read. */
    private val pickMine = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) r.data?.getStringArrayListExtra(PickFilesActivity.EXTRA_FILES).orEmpty().map { java.io.File(it) }.forEach { f ->
            val gone: () -> Unit = { f.parentFile?.deleteRecursively() }
            if (f.extension.lowercase() in IMAGE_TYPES) attachImage(Uri.fromFile(f), gone) else attachFile(Uri.fromFile(f), gone)
        }
    }

    private fun attachFile(uri: Uri, then: () -> Unit = {}) {
        lifecycleScope.launch(Dispatchers.IO) {
            val read = runCatching { Attachments.read(this@ChatActivity, uri) }.getOrNull()
            // A video: shown in the composer and kept with the message.
            // A sound: kept with the message too, with a player (in the composer, then in the bubble).
            val sound = read?.raw?.takeIf { ChatMedia.isAudio(read.name) }?.let { PendingMedia(read.name, it, null) }
            val video = read?.raw?.takeIf { ChatMedia.isVideo(read.name) }?.let { bytes ->
                PendingMedia(read.name, bytes, thumbOf(runCatching {
                    android.media.MediaMetadataRetriever().run {
                        try { setDataSource(this@ChatActivity, uri); getFrameAtTime(1_000_000) ?: frameAtTime } finally { release() }
                    }
                }.getOrNull()))
            }
            then()
            withContext(Dispatchers.Main) {
                when {
                    read == null -> toast(R.string.airanis_file_failed)
                    else -> {
                        pendingFiles = pendingFiles + read.name
                        read.text?.let { pendingDocuments = pendingDocuments + it }
                        read.raw?.let { pendingRaw = pendingRaw + (read.rawName to it) }
                        pendingImages = pendingImages + read.images.map(::encodeImage)
                        video?.let { pendingMedia = pendingMedia + it }
                        sound?.let { pendingMedia = pendingMedia + it }
                        renderAttachments()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A generic app at its first launch: the server first (ServerActivity comes back here once it is chosen).
        if (org.airanis.core.Airanis.needsServer) {
            startActivity(Intent(this, ServerActivity::class.java)); finish(); return
        }
        Ui.window(this)
        options = ChatOptions.load(this)
        Thread { runCatching { ConversationFiles.prune(this) } }.start()
        buildLayout()
        // Back goes back where the person came from (a chat, the home page, a project's page…); the app closes only
        // from the home page.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (back()) return
                isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true
            }
        })
        // Closed by Android while in the background: back to the chat that was open.
        val open = savedInstanceState?.getString(STATE_CONVERSATION)?.let(store::get)
        if (open != null) { conversation = open; render() } else handle(intent)
        renderDrawer()
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                var was = false
                org.airanis.core.Background.syncing.collect { n ->
                    if (was && n == 0) opening = false
                    was = n > 0
                    showSync(was)
                }
            }
        }
        org.airanis.core.CrashLog.showIfAny(this)
        LegalNotice.showOnce(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (conversation.messages.isNotEmpty() && !conversation.temporary) outState.putString(STATE_CONVERSATION, conversation.id)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Opened on a conversation, or for a new chat in a project (see [open]). */
    private fun handle(i: Intent) {
        val id = i.getStringExtra(EXTRA_CONVERSATION)
        val projectId = i.getStringExtra(EXTRA_PROJECT)
        val assistant = i.getStringExtra(EXTRA_ASSISTANT)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val prompt = i.getStringExtra(EXTRA_PROMPT)
        val sharedFiles = i.getStringArrayListExtra(EXTRA_SHARED_FILES).orEmpty()
        val sharedText = i.getStringExtra(EXTRA_SHARED_TEXT).orEmpty()
        val shared = sharedFiles.isNotEmpty() || sharedText.isNotBlank()
        val askPhoto = i.getBooleanExtra(EXTRA_ASK_PHOTO, false)
        val about = i.getStringExtra(EXTRA_ABOUT)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val home = i.getBooleanExtra(EXTRA_HOME, false)
        if (!home && (id != null || about != null || projectId != null || assistant != null || prompt != null || shared)) {
            remember()
            // Opened from another screen of the app (a project, a mini-app…): back opens it again.
            @Suppress("DEPRECATION") val from = i.getParcelableExtra<Intent>(EXTRA_FROM)
            if (from != null) backStack.addLast(Place.Screen(from))
        }
        when {
            home -> goHome()
            id != null -> store.get(id)?.let { stop(); conversation = it } ?: fetchThenShow(id)
            about != null -> startAbout(about)   // a mini-app's "Talk about it": its instructions and tools stay with the conversation
            projectId != null -> newChat(projectId = projectId)
            assistant != null -> newChat(assistant = assistant)
            prompt != null -> newChat(temporary = i.getBooleanExtra(EXTRA_TEMPORARY, false))
            shared -> newChat()
        }
        for (k in listOf(EXTRA_CONVERSATION, EXTRA_PROJECT, EXTRA_ASSISTANT, EXTRA_PROMPT, EXTRA_TEMPORARY, EXTRA_SHARED_FILES, EXTRA_SHARED_TEXT, EXTRA_ASK_PHOTO, EXTRA_ABOUT, EXTRA_HOME, EXTRA_FROM)) i.removeExtra(k)
        render()
        // From the voice assistant: a tool asked for a picture; it goes as soon as it is taken.
        if (askPhoto) { askedPhoto = true; choosePhoto() }
        // From Help: the example goes into the message field, not sent, so it can be changed first.
        if (prompt != null) { input.setText(prompt); input.setSelection(prompt.length); input.requestFocus() }
        if (i.getBooleanExtra(EXTRA_PART, false)) { i.removeExtra(EXTRA_PART); part?.let { attachPart(it) }; part = null }
        // Shared by another app: attached and written in the field, not sent (ShareActivity).
        if (shared) {
            for (path in sharedFiles) {
                val f = java.io.File(path)
                val uri = Uri.fromFile(f)
                // The copy ShareActivity made is not kept once read: it may come from the vault.
                val gone: () -> Unit = { if (f.path.startsWith(java.io.File(cacheDir, ShareActivity.FOLDER).path + "/")) f.parentFile?.deleteRecursively() }
                if (path.substringAfterLast('.', "").lowercase() in IMAGE_TYPES) attachImage(uri, gone) else attachFile(uri, gone)
            }
            if (sharedText.isNotBlank()) {
                val now = input.text.toString()
                input.setText(if (now.isBlank()) sharedText else "$now\n$sharedText"); input.setSelection(input.text.length)
            }
            input.requestFocus()
        }
    }

    /** A conversation this phone does not have yet (a mention in one just shared): read from the store, then shown. */
    private fun fetchThenShow(id: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                val conv = store.get(id)
                if (conv == null) toast(R.string.airanis_unavailable) else if (!isSending()) { conversation = conv; render(); renderDrawer() }
            }
        }
    }

    private val project get() = (if (conversation.isTheirs) null else projects.project(conversation.projectId))

    // ---- shared conversations (Sharing.kt) ---------------------------------------------------------------------

    private var people = listOf<Sharing.Person>()     // the others in the conversation on screen, whom "@" may mean
    private var peopleOf = ""
    private var sharedExpanded = false
    private var resumed = false
    private val follow = object : Runnable {
        override fun run() {
            list.removeCallbacks(this)
            if (!resumed) return
            list.postDelayed(this, FOLLOW_MS)
            val conv = conversation
            if (conv.messages.isEmpty() || conv.temporary || isSending() || !Sharing.isShared(this@ChatActivity, conv)) return
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { store.refresh(conv.id) }
                withContext(Dispatchers.Main) { if (conversation.id == conv.id) showNews() }
            }
        }
    }

    /** What the sync brought into the conversation on screen, if anything. */
    private fun showNews() {
        if (isSending() || conversation.temporary) return
        val kept = store.get(conversation.id) ?: return
        val now = conversation
        if (kept.updatedAt < now.updatedAt || (kept.updatedAt == now.updatedAt && kept.messages.size == now.messages.size)) return
        editingIndex?.let { i -> if (kept.messages.getOrNull(i)?.content != now.messages.getOrNull(i)?.content) cancelEdit() }
        // The pictures attached in this session are only here: they go again with the next question.
        conversation = kept.copy(messages = kept.messages.mapIndexed { i, m ->
            now.messages.getOrNull(i)?.takeIf { it.images.isNotEmpty() && it.content == m.content }?.let { m.copy(images = it.images, zone = it.zone) } ?: m })
        val stay = kept.messages.size != now.messages.size && list.canScrollVertically(1)     // reading higher up
        render(toEnd = !stay)
    }

    private fun renderSharing() {
        val conv = conversation
        val shared = !conv.temporary && Sharing.isShared(this, conv)
        val me = Sharing.me(this)
        adapter.author = { m -> Sharing.other(this, conv, m, me) }
        adapter.inert = shared
        // A branch of a shared conversation: the files made there are still read through it.
        Sharing.open = conv.takeIf { shared } ?: conv.messages.firstNotNullOfOrNull { m -> m.creations.firstNotNullOfOrNull { it.sharedIn } }
            ?.let { Conversation(id = it.optString("id")).from(it.optString("owner"), "") }
        Sharing.visible = if (resumed && conv.messages.isNotEmpty()) conv.id else ""
        if (conv.messages.isNotEmpty()) Sharing.seen(this, conv.id)
        if (!actionMode) input.hint = getString(if (shared) R.string.airanis_message_shared_hint else R.string.airanis_message_hint)
        val key = if (shared) conv.id + conv.messages.isEmpty() else ""
        if (key == peopleOf) return
        peopleOf = key; people = emptyList(); suggestNames()
        if (shared) lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { Sharing.people(this@ChatActivity, conv, saved = store.get(conv.id)?.base != null) }
            withContext(Dispatchers.Main) { if (peopleOf == key) { if (got.isSuccess) people = got.getOrThrow() else peopleOf = ""; suggestNames() } }
        }
    }

    /** The people "@…" may mean, above the message field; a touch writes the name. */
    private fun suggestNames() {
        if (!::namesRow.isInitialized) return
        val cursor = input.selectionStart.coerceAtLeast(0)
        val all = Sharing.everyone(this, conversation, people)
        val (at, found) = if (actionMode) -1 to emptyList() else Sharing.suggestions(input.text.substring(0, cursor), all)
        if (at >= 0 && Sharing.mayInvite(conversation) && Sharing.contacts(this) == null) loadContacts { suggestNames() }
        val news = if (actionMode || '@' !in input.text) emptyList() else Sharing.mentioned(input.text.toString(), all).filter { it.outside }
        announced = news.map { it.id }.toSet()
        inviteLine.text = if (news.isEmpty()) "" else getString(R.string.airanis_will_share, news.joinToString(", ") { it.name })
        inviteLine.visibility = if (news.isEmpty()) View.GONE else View.VISIBLE
        namesRow.removeAllViews()
        for (p in found.take(8)) namesRow.addView(Ui.chip(this, "@${p.name}", false) {
            input.text.replace(at, input.selectionStart.coerceAtLeast(at), "@${p.name} ")
        }, Ui.lp(-2).apply { marginEnd = Ui.dp(this@ChatActivity, 8) })
        namesScroll.visibility = if (found.isEmpty()) View.GONE else View.VISIBLE
    }

    private lateinit var commandsList: LinearLayout
    private lateinit var commandsScroll: android.widget.ScrollView
    private lateinit var commandLine: android.widget.TextView
    private var commandsAsked = false

    /** Commands are for the server's tools: not without a server, nor when the phone's own model answers. */
    private fun mayCommand() = !Airanis.config.local && !actionMode && Auth(this).isSignedIn && !org.airanis.core.LocalModel.answersHere(this) &&
        conversation.extra.optJSONObject("miniapp")?.has("responder") != true

    /** "/" and the first letters: the commands; once one is written, what it expects and the file it will work on. */
    private fun suggestCommands() {
        if (!::commandLine.isInitialized) return
        val text = input.text.toString()
        if (suggestThings(text)) return
        val typed = text.trimStart().startsWith("/") && mayCommand()
        val tools = if (typed) Commands.list() else emptyList()
        if (tools == null && !commandsAsked) {
            commandsAsked = true
            lifecycleScope.launch(Dispatchers.IO) { Commands.load(); withContext(Dispatchers.Main) { commandsAsked = false; suggestCommands() } }
        }
        val mine = if (text.trimStart().startsWith("/") && mayShorten()) shortcuts.list() else emptyList()
        val all = Shortcuts.withCommands(mine, tools.orEmpty(), getString(R.string.airanis_shortcuts))
        val c = Commands.named(text, all)
        val found = Commands.matching(text.substring(0, input.selectionStart.coerceIn(0, text.length)), all).let { if (it == listOf(c)) emptyList() else it }
        commandsList.removeAllViews()
        for (x in found.take(60)) commandsList.addView(Ui.column(this).apply {
            setPadding(Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 8), Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 8))
            background = Ui.pressable(this@ChatActivity, Ui.round(Ui.surface(this@ChatActivity), 10f, this@ChatActivity))
            addView(Ui.text(this@ChatActivity, "/${x.name}", Ui.T.BODY, Ui.fg(this@ChatActivity), 1))
            addView(Ui.text(this@ChatActivity, listOf(x.title, x.group).filter { it.isNotBlank() }.joinToString(" · "), Ui.T.SMALL, Ui.muted(this@ChatActivity), 1))
            setOnClickListener {
                val rest = input.text.substring(input.selectionStart.coerceAtLeast(0)).trimStart()
                input.setText("/${x.name} $rest"); input.setSelection(x.name.length + 2)
            }
        }, Ui.lp())
        commandsScroll.visibility = if (found.isEmpty()) View.GONE else View.VISIBLE
        commandLine.visibility = if (c == null || found.isNotEmpty()) View.GONE else View.VISIBLE
        if (c == null) return
        if (Shortcuts.called(text, mine) == null) { commandLine.text = expected(c); return }
        val written = Shortcuts.expand(text, mine)                // what will be sent, and what the command in it expects
        commandLine.text = listOfNotNull(getString(R.string.airanis_shortcut_sends, if (written.length > 200) written.take(200) + "…" else written),
            Commands.named(written, tools.orEmpty())?.let(::expected)).joinToString("\n")
    }

    private val shortcuts by lazy { Shortcuts(this) }
    /** The person's own "/" ([Shortcuts]): with or without a server's commands, but not for a child, nor where the message is not for the chat. */
    private fun mayShorten() = !actionMode && !org.airanis.core.ParentalControl.isChild(this) && conversation.extra.optJSONObject("miniapp")?.has("responder") != true
    /** The message in the field, as it is sent: a shortcut written out. */
    private fun written(): String = input.text.toString().trim().let { if (it.startsWith("/") && mayShorten()) Shortcuts.expand(it, shortcuts.list()) else it }

    /** "#word:" and the first letters: what a tool server lets a message name ([Mentions]). True: something is offered. */
    private fun suggestThings(text: String): Boolean {
        val cursor = input.selectionStart.coerceIn(0, text.length)
        val typed = Mentions.typed(text.substring(0, cursor))?.takeIf { mayCommand() } ?: return false
        val got = Mentions.of(typed.word)
        if (got == null) {
            if (!thingsAsked) {
                thingsAsked = true
                lifecycleScope.launch(Dispatchers.IO) { Mentions.load(typed.word); withContext(Dispatchers.Main) { thingsAsked = false; suggestCommands() } }
            }
            return false
        }
        val found = Mentions.offered(typed.letters, got).take(30)
        if (found.isEmpty() && (got.help.isBlank() || typed.letters.isNotEmpty())) return false
        commandsList.removeAllViews()
        if (got.help.isNotBlank()) commandsList.addView(Ui.text(this, got.help, Ui.T.SMALL, Ui.muted(this), 3).apply {
            setPadding(Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 6), Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 6))
        }, Ui.lp())
        for (x in found) commandsList.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@ChatActivity, 10), Ui.dp(this@ChatActivity, 6), Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 6))
            background = Ui.pressable(this@ChatActivity, Ui.round(Ui.surface(this@ChatActivity), 10f, this@ChatActivity))
            addView(thumbnail(x), LinearLayout.LayoutParams(Ui.dp(this@ChatActivity, 40), Ui.dp(this@ChatActivity, 40)).apply { marginEnd = Ui.dp(this@ChatActivity, 12) })
            addView(Ui.column(this@ChatActivity).apply {
                addView(Ui.text(this@ChatActivity, x.title.ifBlank { x.text }, Ui.T.BODY, Ui.fg(this@ChatActivity), 1))
                if (x.detail.isNotBlank()) addView(Ui.text(this@ChatActivity, x.detail, Ui.T.SMALL, Ui.muted(this@ChatActivity), 1))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener {
                val start = text.substring(0, typed.at); val rest = text.substring(cursor).trimStart()
                val said = Mentions.written(typed.word, x, start + rest, start)
                input.setText(start + said + rest); input.setSelection(start.length + said.length)
            }
        }, Ui.lp())
        commandsScroll.visibility = View.VISIBLE
        commandLine.visibility = View.GONE
        return true
    }
    private var thingsAsked = false

    /** Its picture over its first letter: the letter stays for one with none, or that does not come. */
    private fun thumbnail(x: Mentions.Thing) = android.widget.FrameLayout(this).apply {
        background = Ui.round(Ui.surface2(this@ChatActivity), 10f, this@ChatActivity)
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(Ui.text(this@ChatActivity, x.title.ifBlank { x.text }.take(1).uppercase(), Ui.T.BODY, Ui.muted(this@ChatActivity), 1).apply { gravity = android.view.Gravity.CENTER },
            android.widget.FrameLayout.LayoutParams(-1, -1))
        if (x.image.isNotBlank()) addView(android.widget.ImageView(this@ChatActivity).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            RemoteImages.load(this, x.image, RemoteImages.THUMB)
        }, android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    private fun expected(c: Commands.Command): String {
        val lines = mutableListOf(listOfNotNull(c.title, c.text?.let { it.description.ifBlank { it.name } }).joinToString(" · "))
        if (c.options.isNotEmpty()) lines += getString(R.string.airanis_command_options, c.options.joinToString(" ") { it.name + "=" + if (it.required) "*" else "" })
        if (c.kinds.isNotEmpty() && pendingImages.isEmpty() && pendingFiles.isEmpty()) {
            val last = Commands.latest(c, conversation.messages)
            if (last != null) lines += getString(R.string.airanis_command_file, last.name.ifBlank { getString(R.string.airanis_command_last) })
            else if (c.needs.isNotEmpty()) lines += getString(R.string.airanis_command_needs, c.needs.joinToString(", ") { getString(when (it) {
                "image" -> R.string.airanis_kind_image; "sound" -> R.string.airanis_kind_sound; "video" -> R.string.airanis_kind_video; else -> R.string.airanis_kind_document }) })
        }
        return lines.joinToString("\n")
    }

    /** [text] begins with "/": sent once its command is known, and agreed to when it cannot be undone. True: taken care of here. */
    private fun commandFirst(text: String): Boolean {
        if (!text.startsWith("/") || !mayCommand() || !org.airanis.core.Net.online(this)) return false
        val conv = conversation
        val all = Commands.list()
        if (all == null) {
            inviting = true
            lifecycleScope.launch(Dispatchers.IO) {
                Commands.load()
                withContext(Dispatchers.Main) { inviting = false; if (conversation.id == conv.id) sendMessage(text) }
            }
            return true
        }
        val c = Commands.named(text, all)?.takeIf { it.confirm } ?: return false
        Popup(this).setTitle("/${c.name}").setMessage(getString(R.string.airanis_command_confirm, c.title))
            .setPositiveButton(R.string.airanis_command_run) { _, _ -> if (conversation.id == conv.id && !bringIn(text)) deliver(text) }
            .setNegativeButton(android.R.string.cancel, null).show()
        return true
    }

    private var announced = emptySet<String>()        // those [inviteLine] says the message would bring in
    private var inviting = false
    private var contactsAsked = 0L

    /** Reads whom this person may write to; [then] once read (not when it failed: asked again a little later). */
    private fun loadContacts(then: () -> Unit) {
        val now = System.currentTimeMillis()
        if (!Auth(this).isSignedIn || now - contactsAsked < 3000) return
        contactsAsked = now
        lifecycleScope.launch(Dispatchers.IO) {
            if (runCatching { Sharing.loadContacts(this@ChatActivity) }.isSuccess) withContext(Dispatchers.Main) { then() }
        }
    }

    /** "@Name" of someone who is not in the conversation: it is shared with them, then [text] goes. In a conversation
     *  already begun the person is asked first: what was said before would be read too. True: taken care of here. */
    private fun bringIn(text: String): Boolean {
        val conv = conversation
        if (inviting) return true
        if (!Sharing.mayInvite(conv) || !AT_NAME.containsMatchIn(text)) return false
        if (Sharing.contacts(this) == null && org.airanis.core.Net.online(this)) {
            inviting = true
            lifecycleScope.launch(Dispatchers.IO) {
                val read = runCatching { Sharing.loadContacts(this@ChatActivity) }.isSuccess
                withContext(Dispatchers.Main) { inviting = false; if (conversation.id == conv.id) { if (read) sendMessage(text) else deliver(text) } }
            }
            return true
        }
        val news = Sharing.mentioned(text, Sharing.everyone(this, conv, people)).filter { it.outside }
        if (news.isEmpty()) return false
        val names = news.joinToString(", ") { it.name }
        if (conv.messages.isEmpty() && announced == news.map { it.id }.toSet()) { invite(news, names, text); return true }
        Popup(this).setTitle(getString(R.string.airanis_invite_title, names))
            .setMessage(getString(if (conv.messages.isEmpty()) R.string.airanis_invite_new else R.string.airanis_invite_all, names))
            .setPositiveButton(R.string.airanis_invite_send) { _, _ -> if (conversation.id == conv.id) invite(news, names, text) }
            .setNegativeButton(R.string.airanis_invite_without) { _, _ -> if (conversation.id == conv.id) deliver(text) }
            .setNeutralButton(android.R.string.cancel, null).show()
        return true
    }

    private fun invite(news: List<Sharing.Person>, names: String, text: String) {
        inviting = true
        val conv = conversation
        val titled = conv.copy(title = conv.title.ifBlank { text.lineSequence().first().take(48) }, updatedAt = if (conv.messages.isEmpty()) System.currentTimeMillis() else conv.updatedAt)
        lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching { Sharing.invite(this@ChatActivity, store, titled, news) }
            val there = done.getOrNull()?.let { c -> runCatching { Sharing.people(this@ChatActivity, c, saved = true) }.getOrNull() }
            withContext(Dispatchers.Main) {
                inviting = false
                if (conversation.id != conv.id) return@withContext
                val kept = done.getOrNull()
                if (kept == null) {
                    // A new one was taken back from the store: it starts again under another name.
                    if (conv.messages.isEmpty()) conversation = conv.copy(id = java.util.UUID.randomUUID().toString())
                    Notice.makeText(this@ChatActivity, getString(R.string.airanis_invite_failed, names, done.exceptionOrNull()?.message.orEmpty()), Toast.LENGTH_LONG).show()
                    return@withContext
                }
                conversation = kept
                if (there != null) { people = there; peopleOf = kept.id + false }
                deliver(text)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Back on the home page (or a chat): continuous listening ends; it lives with the assistant and the app in the
        // background, not while the person uses the app.
        org.airanis.core.AssistantSettings(this).let { if (it.continuous) { it.continuous = false; org.airanis.core.WakeService.stop(this) } }
        val auth = Auth(this)
        if (auth.sessionExpiredNotice) {
            auth.clearNotice()
            Popup(this).setTitle(R.string.airanis_session_expired_title)
                .setMessage(R.string.airanis_session_expired_message)
                .setPositiveButton(R.string.airanis_sign_in) { _, _ -> auth.begin(this) }
                .setNegativeButton(R.string.airanis_later, null).show()
        }
        render()
        list.postDelayed(follow, FOLLOW_MS)
        if (store.warm) renderDrawer()          // a setting changed meanwhile (coloured icons…) shows at once
        refreshGrid()
        Updates.check(this)
        org.airanis.core.NewVersion.checkIfDue(this)
        // A generic app reads its server's settings once signed in (memory names, groups…: never public).
        if (Airanis.config.serverChoice && auth.isSignedIn) lifecycleScope.launch(Dispatchers.IO) {
            if (org.airanis.core.ServerConfig.refresh(this@ChatActivity)) withContext(Dispatchers.Main) { render(); renderDrawer(); refreshGrid() }
        }
        // Work without the app on screen: sync, reminders' alarms, messages written offline; instant notifications.
        org.airanis.core.Background.start(this)
        org.airanis.core.Background.syncSoon(this)
        if (auth.isSignedIn && !pushAsked) { pushAsked = true; org.airanis.core.Push.setup(this) }
        // The position goes with each message: asked once (the answer is Android's to keep), then kept fresh.
        if (auth.isSignedIn && org.airanis.core.UserLocation.usePhone(this) && !org.airanis.core.UserLocation.permitted(this)
            && !drawerPrefs.getBoolean("location_asked", false)) {
            drawerPrefs.edit().putBoolean("location_asked", true).apply()
            locationPermission.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
        } else org.airanis.core.UserLocation.refresh(this)
        org.airanis.core.Outbox.onAnswered = { id ->
            runOnUiThread {
                if (id == conversation.id && !isSending()) store.get(id)?.let { conversation = it }
                render(); renderDrawer()
            }
            id == conversation.id
        }
        lifecycleScope.launch(Dispatchers.IO) {
            org.airanis.core.Background.shown(applicationContext) {
                runCatching { store.sync() }
                runCatching { pins.sync() }
            }
            withContext(Dispatchers.Main) {
                showNews()
                render()                     // also the pins, which may have changed on another phone
                renderDrawer()
            }
        }
    }

    // ---- layout ------------------------------------------------------------------------------------------------

    private fun buildLayout() {
        val c = this
        val content = Ui.column(c).apply { setBackgroundColor(Ui.bg(c)) }
        val bar = Ui.topBar(this, getString(R.string.airanis_app_name), leftIcon = R.drawable.airanis_ic_menu,
            onLeft = { renderDrawer(); drawer.openDrawer(Gravity.START) },
            actions = Menus.entries(this, "top_bar").mapNotNull { e -> menuItem(e)?.let { e to it } }.take(5)
                .also { top -> temporaryAction = top.indexOfFirst { it.first.action == "temporary" }
                    chatAppAction = top.indexOfFirst { it.first.action == "chat_app" }
                    eraseAction = top.indexOfFirst { it.first.action == "erase" } }
                .map { (_, i) -> Ui.Action(i.iconRes, i.label) { i.run() } })
        title = bar.findViewWithTag("title")
        title.setOnClickListener { goHome() }
        topBar = bar
        content.addView(bar, Ui.lp())
        chatActionsRow = Ui.row(c).apply { setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 12), Ui.dp(c, 6)) }
        chatActions = android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false; visibility = View.GONE; addView(chatActionsRow)
        }
        content.addView(chatActions, Ui.lp())

        val middle = FrameLayout(c)
        list = RecyclerView(c).apply {
            layoutManager = LinearLayoutManager(c).apply { stackFromEnd = true }
            adapter = this@ChatActivity.adapter
            // An answer that grows is never animated: the change animation (a cross-fade of the cell) flickered at
            // each piece of text.
            (itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
            clipToPadding = false
            setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 8))
            // While an answer is written, touching the list gives the hand back to the person: the list follows the
            // answer again only once back at the bottom.
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) followAnswer = false
                    else if (newState == RecyclerView.SCROLL_STATE_IDLE && !rv.canScrollVertically(1)) followAnswer = true
                }
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy < 0 && rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) followAnswer = false
                }
            })
        }
        middle.addView(list, FrameLayout.LayoutParams(-1, -1))
        home = FrameLayout(c)
        homeFace = buildHomeFace()
        gridFace = buildGridFace()
        home.addView(homeFace, FrameLayout.LayoutParams(-1, -1))
        home.addView(gridFace, FrameLayout.LayoutParams(-1, -1))
        middle.addView(home, FrameLayout.LayoutParams(-1, -1))
        syncPill = buildSyncPill()
        middle.addView(syncPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dp(c, 8) })
        content.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(buildComposer(), Ui.lp())

        drawerList = Ui.column(c).apply { setPadding(Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16)) }
        // The list scrolls, and a footer of icons (settings, account) stays at the bottom.
        val drawerPanel = Ui.column(c).apply {
            setBackgroundColor(Ui.surface(c))
            addView(ScrollView(c).apply { addView(drawerList) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(View(c).apply { setBackgroundColor(Ui.line(c)) }, LinearLayout.LayoutParams(-1, Ui.dp(c, 1)))
            addView(Ui.row(c).apply {
                drawerFooter = this
            }, Ui.lp())
        }
        drawer = DrawerLayout(c).apply {
            addView(content, DrawerLayout.LayoutParams(-1, -1))
            addView(drawerPanel, DrawerLayout.LayoutParams(Ui.dp(c, 300), -1, Gravity.START))
            addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerClosed(v: View) { if (recentExpanded || sharedExpanded) { recentExpanded = false; sharedExpanded = false; renderDrawer() } }
            })
        }
        setContentView(drawer)
    }

    /** "Syncing…" over the chat during the first sync after the app starts; touches go through it. */
    private fun buildSyncPill(): View = Ui.row(this).apply {
        tag = "sync_pill"; visibility = View.GONE
        background = Ui.round(Ui.surface(context), 20f, context, Ui.line(context))
        elevation = Ui.dp(context, 4).toFloat()
        setPadding(Ui.dp(context, 14), Ui.dp(context, 9), Ui.dp(context, 16), Ui.dp(context, 9))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(spinner(), LinearLayout.LayoutParams(Ui.dp(context, 18), Ui.dp(context, 18)))
        addView(Ui.text(context, getString(R.string.airanis_sync_busy), Ui.T.SMALL).apply { setPadding(Ui.dp(context, 10), 0, 0, 0) })
    }

    private fun spinner() = ProgressBar(this).apply {
        indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.accent(context))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The button at the bottom of the drawer turns while a sync runs, whatever started it. */
    private fun showSync(on: Boolean) {
        syncPill.visibility = if (on && opening) View.VISIBLE else View.GONE
        drawerFooter.findViewWithTag<View>("sync")?.let { b ->
            b.findViewWithTag<View>("sync_icon").visibility = if (on) View.GONE else View.VISIBLE
            b.findViewWithTag<View>("sync_spinner").visibility = if (on) View.VISIBLE else View.GONE
            b.isEnabled = !on
            b.contentDescription = getString(if (on) R.string.airanis_sync_busy else R.string.airanis_sync_now)
        }
    }

    private fun syncButton(): View = FrameLayout(this).apply {
        tag = "sync"
        background = Ui.ripple()
        setPadding(0, Ui.dp(context, 14), 0, Ui.dp(context, 14))
        val size = { FrameLayout.LayoutParams(Ui.dp(context, 22), Ui.dp(context, 22), Gravity.CENTER) }
        addView(ImageView(context).apply { tag = "sync_icon"; setImageResource(R.drawable.airanis_ic_refresh); setColorFilter(Ui.fg(context)) }, size())
        addView(spinner().apply { tag = "sync_spinner"; visibility = View.GONE }, size())
        setOnClickListener {
            val app = applicationContext
            if (!org.airanis.core.Net.online(app)) { toast(R.string.airanis_sync_offline); return@setOnClickListener }
            lifecycleScope.launch(Dispatchers.IO) {
                org.airanis.core.Background.syncAll(app)
                val r = org.airanis.core.SyncHealth.report(app)
                withContext(Dispatchers.Main) {
                    if (r.lastError > r.lastOk) toast(R.string.airanis_sync_error)
                    showNews(); render(); renderDrawer()
                }
            }
        }
    }

    private fun buildHomeFace(): LinearLayout = Ui.column(this).apply {
        gravity = Gravity.CENTER
        setPadding(Ui.dp(context, 32), 0, Ui.dp(context, 32), 0)
        val logo = FrameLayout(context).apply {
            tag = "logo_box"
            background = Ui.pressable(context, Ui.oval(Ui.surface(context)))
            contentDescription = getString(R.string.airanis_show_mini_apps)
            addView(ImageView(context).apply { setImageResource(R.drawable.airanis_logo) },
                FrameLayout.LayoutParams(Ui.dp(context, 56), Ui.dp(context, 56), Gravity.CENTER))
            setOnClickListener { remember(); flip(toGrid = true) }
            Ui.bounce(this, 0.9f)
        }
        // A finger that presses the logo, until the grid has been opened once: that is where the mini-apps are.
        val finger = ImageView(context).apply {
            setImageResource(R.drawable.airanis_ic_touch); setColorFilter(Ui.fg(context)); alpha = 0f
            tag = "logo_finger"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(FrameLayout(context).apply {
            clipChildren = false; clipToPadding = false
            addView(logo, FrameLayout.LayoutParams(Ui.dp(context, 84), Ui.dp(context, 84), Gravity.CENTER))
            addView(finger, FrameLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40), Gravity.BOTTOM or Gravity.END))
        }, LinearLayout.LayoutParams(Ui.dp(context, 120), Ui.dp(context, 112)))
        addView(Ui.text(context, getString(R.string.airanis_logo_hint), Ui.T.SMALL, Ui.accent(context)).apply {
            tag = "logo_hint"; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(0, Ui.dp(context, 2), 0, 0)
        })
        addView(Ui.text(context, getString(R.string.airanis_welcome_title), Ui.T.DISPLAY).apply {
            tag = "welcome_title"
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(context, 20), 0, 0)
        })
        addView(Ui.text(context, getString(R.string.airanis_welcome_message), Ui.T.BODY, Ui.muted(context)).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(context, 6), 0, 0); tag = "welcome"
        })
        addView(Ui.button(context, getString(R.string.airanis_sign_in)) { Auth(this@ChatActivity).begin(this@ChatActivity) }.apply {
            tag = "signin"
        }, Ui.lp(-2).apply { topMargin = Ui.dp(context, 24) })
        // Quick capture: a task, an appointment, a message… acted on without a chat (nothing in the history).
        addView(Ui.chip(context, getString(R.string.airanis_capture), false) { QuickCapture(this@ChatActivity).show() }.apply {
            tag = "capture"
            val bolt = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.airanis_ic_capture)!!.mutate().apply {
                setTint(Ui.accent(context)); setBounds(0, 0, Ui.dp(context, 18), Ui.dp(context, 18))
            }
            setCompoundDrawablesRelative(bolt, null, null, null)
            compoundDrawablePadding = Ui.dp(context, 6)
            setOnLongClickListener { QuickCapture(this@ChatActivity).show(voice = true); true }
        }, Ui.lp(-2).apply { topMargin = Ui.dp(context, 22) })
    }

    private fun buildGridFace(): LinearLayout = Ui.column(this).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        setPadding(Ui.dp(context, 16), Ui.dp(context, 24), Ui.dp(context, 16), 0)
        val header = FrameLayout(context).apply {
            background = Ui.pressable(context, Ui.oval(Ui.surface(context)))
            contentDescription = getString(R.string.airanis_back)
            addView(ImageView(context).apply { setImageResource(R.drawable.airanis_logo) },
                FrameLayout.LayoutParams(Ui.dp(context, 34), Ui.dp(context, 34), Gravity.CENTER))
            setOnClickListener { flip(toGrid = false) }
        }
        addView(header, LinearLayout.LayoutParams(Ui.dp(context, 56), Ui.dp(context, 56)))
        addView(Ui.text(context, getString(R.string.airanis_mini_apps), Ui.T.TITLE).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(context, 12), 0, Ui.dp(context, 16))
        })
        grid = GridLayout(context).apply { columnCount = 4 }
        addView(ScrollView(context).apply { addView(grid) }, LinearLayout.LayoutParams(-2, 0, 1f))
        importMiniApp = Ui.button(context, getString(R.string.airanis_mini_app_import), false) { pickMiniApp.launch(arrayOf("*/*")) }
        addView(importMiniApp, Ui.lp(-2).apply { topMargin = Ui.dp(context, 8); bottomMargin = Ui.dp(context, 12) })
    }

    private fun buildComposer(): View {
        val c = this
        val column = Ui.column(c).apply { setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 12)) }
        attachments = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c)).apply {
            visibility = View.GONE
            setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 6))
            setOnClickListener { clearAttachments() }
        }
        mediaStrip = Ui.row(c)
        mediaScroll = android.widget.HorizontalScrollView(c).apply {
            visibility = View.GONE; isHorizontalScrollBarEnabled = false
            setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 2))
            addView(mediaStrip)
        }
        column.addView(mediaScroll)
        namesRow = Ui.row(c)
        namesScroll = android.widget.HorizontalScrollView(c).apply {
            visibility = View.GONE; isHorizontalScrollBarEnabled = false
            setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 6))
            addView(namesRow)
        }
        column.addView(namesScroll)
        commandsList = Ui.column(c).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4)) }
        commandsScroll = object : android.widget.ScrollView(c) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(Ui.dp(c, 264), View.MeasureSpec.AT_MOST))
        }.apply {
            visibility = View.GONE
            background = Ui.round(Ui.surface(c), 14f, c, Ui.line(c))
            addView(commandsList)
        }
        column.addView(commandsScroll, Ui.lp().apply { bottomMargin = Ui.dp(c, 6) })
        commandLine = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c), 5).apply {
            visibility = View.GONE
            setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 12), Ui.dp(c, 6))
        }
        column.addView(commandLine)
        inviteLine = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c), 2).apply {
            visibility = View.GONE
            setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 12), Ui.dp(c, 6))
        }
        column.addView(inviteLine)
        column.addView(attachments)
        // Correcting a message: a reminder above the field; a touch cancels.
        editBar = Ui.text(c, "", Ui.T.SMALL, Ui.accent(c), 1).apply {
            visibility = View.GONE
            setPadding(Ui.dp(c, 12), Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 6))
            setOnClickListener { cancelEdit() }
        }
        column.addView(editBar)
        // How full the model's context is, once it matters (half full), and when old messages were summarised.
        contextBar = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c), 1).apply {
            visibility = View.GONE
            setPadding(Ui.dp(c, 12), Ui.dp(c, 2), Ui.dp(c, 12), Ui.dp(c, 4))
            setOnClickListener { explainContext() }
        }
        column.addView(contextBar)
        val row = Ui.row(c).apply {
            background = Ui.round(Ui.surface(c), 28f, c, Ui.line(c))
            setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6))
        }
        row.addView(Ui.iconButton(c, R.drawable.airanis_ic_add, getString(R.string.airanis_add), 40) { composerMenu() }.also { plus = it })
        input = EditText(c).apply {
            hint = getString(R.string.airanis_message_hint)
            background = null
            textSize = 16f; typeface = Ui.sans(c); setTextColor(Ui.fg(c)); setHintTextColor(Ui.muted(c))
            maxLines = 6
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10), Ui.dp(c, 8))
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { suggestNames(); suggestCommands() }
        })
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        mic = ImageView(c).apply {
            setImageResource(R.drawable.airanis_ic_mic)
            setPadding(Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9))
            setOnClickListener { dictate() }
        }
        row.addView(mic, LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)).apply { marginEnd = Ui.dp(c, 4) })
        renderMic()
        send = ImageView(c).apply {
            setImageResource(R.drawable.airanis_ic_send)
            setColorFilter(Ui.onPrimary(c))
            background = Ui.pressable(c, Ui.oval(Ui.primary(c)))
            setPadding(Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9), Ui.dp(c, 9))
            contentDescription = getString(R.string.airanis_send)
            setOnClickListener { if (isSending()) stop(forGood = true) else sendMessage() }
        }
        row.addView(send, LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)))
        column.addView(row, Ui.lp())
        // Entries of the drawer pinned to the home page (long press in the drawer), shown as tabs.
        pinsBar = Ui.row(c).apply {
            visibility = View.GONE
            background = Ui.round(Ui.surface(c), 50f, c, Ui.line(c))
            setPadding(Ui.dp(c, 5), Ui.dp(c, 5), Ui.dp(c, 5), Ui.dp(c, 5))
        }
        column.addView(pinsBar, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        // Hidden pinned entries: a small handle says they are there; swiped up (or touched) they show.
        pinsHandle = FrameLayout(c).apply {
            visibility = View.GONE
            contentDescription = getString(R.string.airanis_pins_show)
            addView(View(c).apply { background = Ui.round(Ui.line(c), 50f, c) },
                FrameLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 4), Gravity.CENTER))
            setOnClickListener { showPins(true) }
        }
        column.addView(pinsHandle, LinearLayout.LayoutParams(-1, Ui.dp(c, 18)).apply { topMargin = Ui.dp(c, 4) })
        composerBox = column
        return column
    }

    private fun showPins(open: Boolean) {
        if (open == pinsOpen) return
        pinsOpen = open
        (composerBox as? android.view.ViewGroup)?.let { android.transition.TransitionManager.beginDelayedTransition(it) }
        pinsBar.visibility = if (hasPins && pinsOpen) View.VISIBLE else View.GONE
        pinsHandle.visibility = if (hasPins && !pinsOpen) View.VISIBLE else View.GONE
    }

    /** A vertical swipe that starts on the composer: up shows the pinned entries, down hides them. The touch goes on
     *  to the views as usual (typing, buttons). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (::composerBox.isInitialized && hasPins) when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                val at = IntArray(2).also { composerBox.getLocationOnScreen(it) }
                swipeDone = false
                swipeStartY = if (composerBox.isShown && ev.rawY >= at[1] && ev.rawY <= at[1] + composerBox.height) ev.rawY else -1f
                swipeStartX = ev.rawX
            }
            android.view.MotionEvent.ACTION_MOVE -> if (swipeStartY >= 0 && !swipeDone) {
                val dy = ev.rawY - swipeStartY
                val dx = ev.rawX - swipeStartX
                if (kotlin.math.abs(dy) > Ui.dp(this, 36) && kotlin.math.abs(dy) > 2 * kotlin.math.abs(dx)) {
                    swipeDone = true
                    showPins(dy < 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---- state -------------------------------------------------------------------------------------------------

    /** Action mode (composer menu): the next message is an objective the assistant reaches on its own. */
    private var actionMode = false
        set(v) { field = v; if (::input.isInitialized) input.hint = getString(if (v) R.string.airanis_action_hint else R.string.airanis_message_hint) }

    private fun startAction(objective: String) {
        input.setText("")
        actionMode = false
        lifecycleScope.launch(Dispatchers.IO) {
            val task = runCatching { AgentApi.start(objective) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (task == null) { toast(R.string.airanis_unavailable); input.setText(objective); actionMode = true }
                else AgentTaskActivity.open(this@ChatActivity, task.id)
            }
        }
    }

    private fun isSending() = job?.isActive == true

    private fun renderContext() {
        if (!::contextBar.isInitialized) return
        val r = org.airanis.core.ContextGauge.get(this, conversation.id)?.takeIf { conversation.messages.isNotEmpty() }
        val text = when {
            r == null -> ""
            r.compressed > 0 -> getString(R.string.airanis_context_compressed, r.percent, r.compressed)
            r.percent >= 50 -> getString(R.string.airanis_context_used, r.percent)
            else -> ""
        }
        contextBar.text = text
        contextBar.setTextColor(if (r != null && r.percent >= 85) Ui.danger(this) else Ui.muted(this))
        contextBar.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun explainContext() {
        val r = org.airanis.core.ContextGauge.get(this, conversation.id) ?: return
        Popup(this).setTitle(R.string.airanis_context)
            .setMessage(getString(R.string.airanis_context_explain, r.percent, r.tokens, r.size) +
                (if (r.compressAt > 0) "\n\n" + getString(R.string.airanis_context_explain_compress, r.compressAt) else "") +
                (if (r.compressed > 0) "\n\n" + getString(R.string.airanis_context_explain_compressed, r.compressed) else ""))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    /**
     * A new chat about something of a mini-app ([discuss]). Its "prepare" tool, called first, may add to it (the
     * model's instructions, a greeting, buttons); its "greeting" becomes the first answer, its picture above it.
     */
    private fun startAbout(about: JSONObject) {
        newChat()
        val own = JSONObject(about.toString()).apply { remove("prepare") }
        conversation = conversation.copy(title = own.optString("title"), extra = JSONObject().put("miniapp", own))
        greet(own)
        val prep = about.optJSONObject("prepare")?.takeIf { it.optString("tool").contains('.') } ?: return
        val id = conversation.id
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching {
                val (group, tool) = prep.optString("tool").split(".", limit = 2).let { it[0] to it[1] }
                JSONObject(HarnessApi.toolCall(group, tool, JSONObject((prep.optJSONObject("args") ?: JSONObject()).toString())).first)
            }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                if (conversation.id != id || conversation.messages.any { it.role == "user" }) return@withContext
                val merged = JSONObject(own.toString())
                got.optString("context").takeIf { it.isNotBlank() }?.let { ctx ->
                    merged.put("context", listOf(own.optString("context"), ctx).filter { it.isNotBlank() }.joinToString("\n\n"))
                }
                for (k in listOf("greeting", "actions", "responder", "read_aloud", "cast")) got.opt(k)?.let { merged.put(k, it) }
                got.optString("title").takeIf { it.isNotBlank() }?.let { merged.put("title", it) }
                conversation = conversation.copy(title = merged.optString("title"), messages = emptyList(),
                    extra = JSONObject(conversation.extra.toString()).put("miniapp", merged))
                greet(merged)
                readLastIfAuto()                // the character's first words too, when read aloud
            }
        }
    }

    /** The greeting of a mini-app's chat ({"text", "image"}) as its first answer; {{user}}: the person's first name. */
    private fun greet(about: JSONObject) {
        val g = about.optJSONObject("greeting")
        if (g != null) {
            val name = Auth(this).profile?.name.orEmpty().substringBefore(' ').ifBlank { getString(R.string.airanis_you) }
            val text = g.optString("text").replace("{{user}}", name)
            val image = g.optString("image")
            // Other greetings ("alternatives"), swiped on the first answer as long as it is the last one.
            val others = g.optJSONArray("alternatives")?.let { a -> (0 until a.length()).map { a.optString(it).replace("{{user}}", name) } }
                .orEmpty().filter { it.isNotBlank() }
            val versions = if (others.isEmpty() || text.isBlank()) emptyList() else listOf(text) + others
            if (text.isNotBlank() || image.isNotBlank()) conversation = conversation.copy(messages = listOf(Message("assistant", text, image = image, versions = versions)))
        }
        render()
    }

    /** The buttons of a mini-app's chat ("actions"): open one of its pages (the card of the character…) or start over. */
    private fun renderChatActions() {
        val c = this
        val about = conversation.extra.optJSONObject("miniapp")
        val arr = about?.optJSONArray("actions")
        chatActionsRow.removeAllViews()
        // Which mini-app the chat was opened from: its icon and name, a touch opens it again.
        about?.optJSONObject("app")?.takeIf { it.optString("label").isNotBlank() }?.let { app ->
            chatActionsRow.addView(Ui.chip(c, app.optString("label"), true) {
                val id = app.optString("id")
                if (id.isBlank()) toast(R.string.airanis_unavailable) else MiniApps.open(this, id) { toast(R.string.airanis_unavailable) }
            }.apply {
                setCompoundDrawablesRelative(MiniApps.originIcon(c, app, 16, Ui.fg(c)), null, null, null)
                compoundDrawablePadding = Ui.dp(c, 6)
                contentDescription = getString(R.string.airanis_chat_from_mini_app, app.optString("label"))
            }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        }
        conversation.extra.optJSONObject("branchOf")?.takeIf { it.optString("id").isNotBlank() }?.let { from ->
            chatActionsRow.addView(Ui.chip(c, getString(R.string.airanis_branch_of, from.optString("title").ifBlank { "…" }), false) {
                val conv = store.get(from.optString("id"))
                if (conv == null) toast(R.string.airanis_unavailable)
                else if (!isSending()) { remember(); conversation = conv; clearAttachments(); render(); renderDrawer() }
            }.apply {
                setCompoundDrawablesRelative(androidx.core.content.ContextCompat.getDrawable(c, R.drawable.airanis_ic_branch)!!.mutate().apply {
                    setBounds(0, 0, Ui.dp(c, 16), Ui.dp(c, 16)); setTint(Ui.muted(c)) }, null, null, null)
                compoundDrawablePadding = Ui.dp(c, 6); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = Ui.dp(c, 300)
            }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        }
        readAloudKey()?.let { key ->
            chatActionsRow.addView(Ui.chip(c, getString(R.string.airanis_chat_read_aloud), autoRead(key)) {
                getSharedPreferences(READ_PREFS, MODE_PRIVATE).edit().putBoolean(key, !autoRead(key)).apply()
                if (!autoRead(key)) { reader?.release(); reader = null; readingAloud = -1 }
                renderChatActions()
            }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        }
        if (about?.optBoolean("cast") == true) {
            chatActionsRow.addView(Ui.chip(c, getString(R.string.airanis_cast), about.optString("cast_text").isNotBlank()) { editCast() },
                Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        }
        if (about != null && arr != null) for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val restart = a.optBoolean("restart")
            val open = a.optJSONObject("open")
            if (!restart && open == null) continue
            val label = a.optString("label").ifBlank { if (restart) getString(R.string.airanis_chat_restart) else open?.optString("title").orEmpty() }
            chatActionsRow.addView(Ui.chip(c, label, false) {
                if (restart) startAbout(JSONObject(about.toString()))
                else open?.let { PanelMiniAppActivity.page(c, "", it, null) }
            }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        }
        chatActions.visibility = if (chatActionsRow.childCount > 0) View.VISIBLE else View.GONE
    }

    /**
     * A mini-app's chat may offer to read its answers aloud by itself, with the app's voice (the phone's or the
     * server's, as set in the assistant settings): "read_aloud": {"key", "default"} (one choice per key, kept on the
     * phone), or a responder with "speak": true (on by default). Null when the chat offers nothing.
     */
    private fun readAloudKey(): String? {
        val about = conversation.extra.optJSONObject("miniapp") ?: return null
        about.optJSONObject("read_aloud")?.optString("key")?.takeIf { it.isNotBlank() }?.let { return it }
        return about.optJSONObject("responder")?.takeIf { it.optBoolean("speak") }?.optString("tool")?.takeIf { it.isNotBlank() }
    }

    private fun autoRead(key: String? = readAloudKey()): Boolean {
        key ?: return false
        val default = conversation.extra.optJSONObject("miniapp")?.optJSONObject("read_aloud")?.optBoolean("default", true) ?: true
        return getSharedPreferences(READ_PREFS, MODE_PRIVATE).getBoolean(key, default)
    }

    /** The last answer read aloud when the chat says so (see [readAloudKey]). */
    private fun readLastIfAuto() {
        val i = conversation.messages.lastIndex
        if (i >= 0 && conversation.messages[i].role == "assistant" && !conversation.messages[i].failed && autoRead()) {
            readingAloud = -1
            readAloud(i)
        }
    }

    /** [toEnd]: down to the last message (false: the person is reading higher up). */
    private fun render(toEnd: Boolean = true) {
        renderSharing()
        adapter.regenerable = conversation.extra.optJSONObject("miniapp")?.has("responder") != true
        adapter.cast = conversation.extra.optJSONObject("miniapp")?.optBoolean("cast") == true
        renderContext()
        renderChatActions()
        val empty = conversation.messages.isEmpty()
        val signedIn = Auth(this).isSignedIn
        val p = project ?: Sharing.project(this, conversation.projectId.takeIf { conversation.isTheirs })?.project
        homeFace.findViewWithTag<TextView>("welcome_title")?.let { it.text = p?.name ?: conversation.assistant?.name ?: getString(R.string.airanis_welcome_title); starters(it) }
        title.text = when {
            conversation.temporary -> getString(R.string.airanis_temporary_chat)
            p != null && (empty || conversation.title.isBlank()) -> p.name
            conversation.assistant != null && (empty || conversation.title.isBlank()) -> conversation.assistant!!.name
            empty || conversation.title.isBlank() -> getString(R.string.airanis_app_name)
            else -> conversation.title
        }
        home.visibility = if (empty) View.VISIBLE else View.GONE
        // The temporary chat's button in the top bar shows when it is on.
        topBar.findViewWithTag<View>("action_$temporaryAction")?.let { b ->
            b.background = Ui.pressable(this, Ui.oval(if (conversation.temporary) Ui.accent(this) else Ui.surface2(this)))
            ((b as? FrameLayout)?.getChildAt(0) as? ImageView)?.setColorFilter(if (conversation.temporary) Ui.onPrimary(this) else Ui.fg(this))
            b.contentDescription = getString(if (conversation.temporary) R.string.airanis_temporary_leave else R.string.airanis_temporary_chat)
        }
        // In a chat, its app takes the place of the temporary chat's button (which starts another one).
        val app = conversation.app
        val appShown = !empty && (app != null || mayMakeApp())
        topBar.findViewWithTag<View>("action_$chatAppAction")?.let { b ->
            b.visibility = if (appShown) View.VISIBLE else View.GONE
            val on = app != null
            b.background = Ui.pressable(this, Ui.oval(if (on) Ui.accent(this) else Ui.surface2(this)))
            ((b as? FrameLayout)?.getChildAt(0) as? ImageView)?.setColorFilter(if (on) Ui.onPrimary(this) else Ui.fg(this))
            b.contentDescription = getString(if (on) R.string.airanis_chat_app_open else R.string.airanis_chat_app_make)
        }
        if (chatAppAction >= 0) topBar.findViewWithTag<View>("action_$temporaryAction")?.visibility =
            if (empty || conversation.temporary) View.VISIBLE else View.GONE
        // The flame shows once the chat has something to erase.
        topBar.findViewWithTag<View>("action_$eraseAction")?.visibility = if (empty || conversation.isTheirs) View.GONE else View.VISIBLE
        logoHint(empty && signedIn && !gridShown)
        list.visibility = if (empty) View.GONE else View.VISIBLE
        if (!empty) gridShown = false
        if (!flipping) {
            homeFace.visibility = if (gridShown) View.GONE else View.VISIBLE
            gridFace.visibility = if (gridShown) View.VISIBLE else View.GONE
        }
        homeFace.findViewWithTag<View>("signin").visibility = if (signedIn) View.GONE else View.VISIBLE
        homeFace.findViewWithTag<View>("capture").visibility = if (signedIn && p == null && conversation.assistant == null) View.VISIBLE else View.GONE
        renderPins(empty && signedIn && !conversation.temporary && p == null && conversation.assistant == null)
        adapter.messages = conversation.messages
        adapter.busy = isSending()
        adapter.notifyDataSetChanged()
        if (!empty && toEnd) list.scrollToPosition(conversation.messages.size - 1)
        send.setImageResource(if (isSending()) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_send)
        send.contentDescription = getString(if (isSending()) R.string.airanis_stop else R.string.airanis_send)
        resumeAnswer()
    }

    /** The assistant can make one, with its tools (the server's, or the phone's in local mode), for a chat that is kept and led by the model. */
    private fun mayMakeApp() = !conversation.isTheirs && !conversation.temporary && Auth(this).isSignedIn &&
        conversation.extra.optJSONObject("miniapp")?.let { it.has("responder") || it.optBoolean("only") } != true

    /** The top bar's button: opens this chat's app; without one, asks the assistant to make it. */
    private fun openChatApp() {
        conversation.app?.let { ArtifactActivity.openApp(this, it, conversation); return }
        if (isSending() || !mayMakeApp() || conversation.messages.isEmpty()) return
        Popup(this).setTitle(R.string.airanis_chat_app_make).setMessage(R.string.airanis_chat_app_make_message)
            .setPositiveButton(R.string.airanis_chat_app_make_do) { _, _ ->
                if (isSending()) return@setPositiveButton
                val draft = input.text.toString().takeIf { editingIndex == null }.orEmpty()
                finishEdit()
                deliver(getString(R.string.airanis_chat_app_prompt))
                input.setText(draft); input.setSelection(draft.length)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun renderAttachments() {
        val photos = pendingPhotos
        attachments.visibility = if (pendingImages.isEmpty() && pendingFiles.isEmpty()) View.GONE else View.VISIBLE
        mediaStrip.removeAllViews()
        mediaScroll.visibility = if (pendingMedia.isEmpty()) View.GONE else View.VISIBLE
        pendingMedia.forEach { m ->
            if (ChatMedia.isAudio(m.name)) {      // a sound: listen to it before sending (touch again: stop)
                val on = adapter.playing == "pending:${m.name}"
                mediaStrip.addView(Ui.row(this).apply {
                    background = Ui.round(Ui.surface(this@ChatActivity), 14f, this@ChatActivity, Ui.line(this@ChatActivity))
                    setPadding(Ui.dp(this@ChatActivity, 10), 0, Ui.dp(this@ChatActivity, 14), 0)
                    addView(ImageView(this@ChatActivity).apply {
                        setImageResource(if (on) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_play); setColorFilter(Ui.accent(this@ChatActivity))
                        contentDescription = getString(if (on) R.string.airanis_stop else R.string.airanis_play)
                    }, LinearLayout.LayoutParams(Ui.dp(this@ChatActivity, 28), Ui.dp(this@ChatActivity, 28)))
                    addView(Ui.text(this@ChatActivity, m.name, Ui.T.SMALL, Ui.accent(this@ChatActivity), 1).apply {
                        setPadding(Ui.dp(this@ChatActivity, 6), 0, 0, 0); maxWidth = Ui.dp(this@ChatActivity, 180) })
                    setOnClickListener { playPending(m) }
                }, LinearLayout.LayoutParams(-2, Ui.dp(this, 48)).apply { marginEnd = Ui.dp(this@ChatActivity, 8); gravity = android.view.Gravity.CENTER_VERTICAL })
                return@forEach
            }
            mediaStrip.addView(MessageAdapter.mediaTile(this, Ui.dp(this, 72), ChatMedia.isVideo(m.name)) { it.setImageBitmap(m.thumb) }.apply {
                setOnClickListener { clearAttachments() }
                if (m.image.isNotEmpty() && Commands.changesPart()) addView(ImageView(this@ChatActivity).apply {
                    setImageResource(R.drawable.airanis_ic_brush); setColorFilter(android.graphics.Color.WHITE)
                    background = Ui.pressable(this@ChatActivity, Ui.oval(0x99000000.toInt()))
                    val p = Ui.dp(this@ChatActivity, 7); setPadding(p, p, p, p)
                    contentDescription = getString(R.string.airanis_zone_title)
                    setOnClickListener { ZoneEditor.open(this@ChatActivity, { m.bytes }) { h -> if (m in pendingMedia) attachPart(h, m) } }
                }, android.widget.FrameLayout.LayoutParams(Ui.dp(this@ChatActivity, 34), Ui.dp(this@ChatActivity, 34), android.view.Gravity.BOTTOM or android.view.Gravity.END))
            }, LinearLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72)).apply { marginEnd = Ui.dp(this@ChatActivity, 8) })
        }
        val parts = mutableListOf<String>()
        if (photos > 0) parts += resources.getQuantityString(R.plurals.airanis_images, photos, photos).trim('[', ']')
        if (pendingFiles.isNotEmpty()) parts += pendingFiles.joinToString(", ")
        attachments.text = getString(R.string.airanis_attached, parts.joinToString(" · "))
        if (!actionMode) input.hint = getString(if (pendingZone != null) R.string.airanis_zone_say
            else if (!conversation.temporary && Sharing.isShared(this, conversation)) R.string.airanis_message_shared_hint else R.string.airanis_message_hint)
        suggestCommands()
    }

    private fun clearAttachments() {
        if (adapter.playing.startsWith("pending:")) stopPlaying()
        pendingImages = emptyList(); pendingFiles = emptyList(); pendingDocuments = emptyList(); pendingRaw = emptyList(); pendingPhotos = 0; pendingZone = null
        pendingMedia = emptyList(); renderAttachments()
    }

    /** The home page: a new chat, the logo side (the title of the top bar, the app's name in the drawer). It is the
     *  root: going there forgets the way back ([clear]), unless back itself goes there. */
    private fun goHome(clear: Boolean = true) {
        if (clear) backStack.clear()
        newChat()
        if (gridShown) flip(toGrid = false)
    }

    // ---- back ----------------------------------------------------------------------------------------------------

    /** Where the person was before going elsewhere in the app: the home page, the mini-app grid, a conversation, or
     *  another screen (a project's page, a mini-app…) that opened a chat. */
    private sealed interface Place {
        object Home : Place
        object Grid : Place
        data class Chat(val id: String) : Place
        data class Screen(val intent: Intent) : Place
    }
    private val backStack = ArrayDeque<Place>()

    private fun here(): Place = when {
        gridShown -> Place.Grid
        conversation.messages.isNotEmpty() && !conversation.temporary -> Place.Chat(conversation.id)
        else -> Place.Home
    }

    /** Called before going somewhere else, so that back comes here again. */
    private fun remember() {
        val p = here()
        if (backStack.lastOrNull() != p) backStack.addLast(p)
        while (backStack.size > 40) backStack.removeFirst()
    }

    /** One step back; false at the home page with nothing left behind (the app then closes, as Android does). */
    private fun back(): Boolean {
        if (drawer.isDrawerOpen(Gravity.START)) { drawer.closeDrawers(); return true }
        if (restorePrevious()) return true
        if (gridShown) { flip(toGrid = false); return true }
        if (here() != Place.Home) { goHome(); return true }
        return false
    }

    private fun restorePrevious(): Boolean {
        while (backStack.isNotEmpty()) if (restore(backStack.removeLast())) return true
        return false
    }

    /** Shows [p] again; false when it is where the person already is, or no longer exists (skipped). */
    private fun restore(p: Place): Boolean = when (p) {
        Place.Home -> if (here() == Place.Home) false else { goHome(clear = false); true }
        Place.Grid -> if (gridShown) false else {
            if (conversation.messages.isNotEmpty()) newChat()
            flip(toGrid = true); true
        }
        is Place.Chat -> {
            val conv = if (p.id == conversation.id && !gridShown) null else store.get(p.id)?.takeIf { !it.archived }
            if (conv == null) false else {
                finishEdit(); stop(); conversation = conv
                if (gridShown) flip(toGrid = false)
                render(); true
            }
        }
        is Place.Screen -> {
            // What was under that screen first, so that back from it comes there.
            var under = false
            while (!under && backStack.isNotEmpty() && backStack.last() !is Place.Screen) under = restore(backStack.removeLast())
            if (!under && here() != Place.Home) goHome(clear = false)
            runCatching { startActivity(p.intent) }.isSuccess
        }
    }

    /** Under the name of the chat's assistant: its ideas to start with, written in the field when touched. */
    private fun starters(title: TextView) {
        val around = title.parent as? LinearLayout ?: return
        around.findViewWithTag<View>("starters")?.let(around::removeView)
        val ideas = conversation.assistant?.starters.orEmpty()
        if (ideas.isEmpty() || conversation.messages.isNotEmpty()) return
        around.addView(Ui.group(this, *ideas.map { idea -> Ui.listRow(this, idea) { input.setText(idea); input.setSelection(idea.length); input.requestFocus() } }.toTypedArray())
            .apply { tag = "starters" }, around.indexOfChild(title) + 1, Ui.lp().apply { topMargin = Ui.dp(this@ChatActivity, 16) })
    }

    private fun newChat(temporary: Boolean = false, projectId: String? = null, assistant: JSONObject? = null) {
        finishEdit()
        stop()
        val theirs = if (projects.project(projectId) == null) Sharing.project(this, projectId) else null
        conversation = Conversation(temporary = temporary, projectId = projectId).let { if (theirs == null) it else it.from(theirs.owner, theirs.ownerName) }
            .let { if (assistant == null) it else it.copy(extra = JSONObject(it.extra.toString()).put("assistant", assistant)) }
        clearAttachments()
        input.setText("")
        render()
    }

    // ---- flip between home page and mini-apps ------------------------------------------------------------------

    /** 3D flip of the home page. Running animations are cancelled first, so a double tap never leaves both faces
     *  visible on top of each other. */
    private val hintPrefs by lazy { getSharedPreferences("airanis_hints", MODE_PRIVATE) }

    private var pressLogo: () -> Unit = {}
    private val pressAgain = Runnable { pressLogo() }

    /** The finger pressing the logo (home page), shown until the mini-app grid has been opened once. */
    private fun logoHint(show: Boolean) {
        val finger = homeFace.findViewWithTag<View>("logo_finger") ?: return
        val caption = homeFace.findViewWithTag<View>("logo_hint")
        val on = show && !hintPrefs.getBoolean("grid_opened", false)
        caption?.visibility = if (on) View.VISIBLE else View.GONE
        finger.animate().cancel()
        finger.removeCallbacks(pressAgain)        // else each return to the home page adds one more loop
        if (!on) { finger.alpha = 0f; return }
        val d = resources.displayMetrics.density
        fun press() {
            if (hintPrefs.getBoolean("grid_opened", false) || !finger.isAttachedToWindow) { finger.alpha = 0f; return }
            finger.translationX = 18 * d; finger.translationY = 18 * d; finger.scaleX = 1f; finger.scaleY = 1f; finger.alpha = 0f
            finger.animate().alpha(1f).translationX(-6 * d).translationY(-10 * d).setDuration(650).withEndAction {
                finger.animate().scaleX(0.82f).scaleY(0.82f).setDuration(160).withEndAction {
                    homeFace.findViewWithTag<View>("logo_box")?.let { l -> l.animate().scaleX(0.92f).scaleY(0.92f).setDuration(120)
                        .withEndAction { l.animate().scaleX(1f).scaleY(1f).setDuration(160) } }
                    finger.animate().scaleX(1f).scaleY(1f).setDuration(160).withEndAction {
                        finger.animate().alpha(0f).setStartDelay(500).setDuration(400).withEndAction {
                            finger.animate().setStartDelay(0); finger.postDelayed(pressAgain, 1400)
                        }
                    }
                }
            }
        }
        pressLogo = { press() }
        finger.post(pressAgain)
    }

    private fun flip(toGrid: Boolean) {
        if (gridShown == toGrid && !flipping) return
        if (toGrid && !hintPrefs.getBoolean("grid_opened", false)) { hintPrefs.edit().putBoolean("grid_opened", true).apply(); logoHint(false) }
        if (toGrid) refreshGrid()
        gridShown = toGrid
        val from = if (toGrid) homeFace else gridFace
        val to = if (toGrid) gridFace else homeFace
        for (v in listOf(from, to)) { v.animate().cancel(); v.cameraDistance = 12000f * resources.displayMetrics.density }
        to.visibility = View.GONE; to.rotationY = 0f
        flipping = true
        from.animate().rotationY(90f).setDuration(150).withEndAction {
            from.visibility = View.GONE; from.rotationY = 0f
            to.rotationY = -90f; to.visibility = View.VISIBLE
            to.animate().rotationY(0f).setDuration(150).withEndAction { flipping = false; render() }.start()
        }.start()
    }

    /** Native mini-apps registered by the app, filtered by the store's catalog when it has one, plus the catalog's
     *  web mini-apps (config.url). Signed out: the grid shows what exists, and a touch asks to sign in. */
    private fun refreshGrid() {
        lifecycleScope.launch(Dispatchers.IO) {
            val hidden = ChatOptions.hiddenMiniApps(this@ChatActivity)
            val apps = MiniApps.available(this@ChatActivity).filter { it.id !in hidden }
            withContext(Dispatchers.Main) { renderGrid(apps, Auth(this@ChatActivity).isSignedIn) }
        }
    }

    private fun renderGrid(apps: List<MiniApp>, signedIn: Boolean) {
        grid.removeAllViews()
        importMiniApp.visibility = if (MiniAppImport.offered(this)) View.VISIBLE else View.GONE
        if (apps.isEmpty()) {
            grid.addView(Ui.text(this, getString(R.string.airanis_no_mini_apps), Ui.T.SMALL, Ui.muted(this)))
            return
        }
        val width = minOf(Ui.dp(this, 84), (resources.displayMetrics.widthPixels - Ui.dp(this, 40)) / 4 - Ui.dp(this, 8))
        for (app in apps) {
            val tile = Ui.column(this).apply {
                gravity = Gravity.CENTER
                background = Ui.pressable(context, Ui.round(Ui.surface(context), 22f, context))
                contentDescription = app.label
                layoutParams = GridLayout.LayoutParams().apply {
                    this.width = width; height = Ui.dp(context, 100); setMargins(Ui.dp(context, 4), Ui.dp(context, 6), Ui.dp(context, 4), Ui.dp(context, 6))
                }
                addView(ImageView(context).apply { MiniApps.icon(this, app); setColorFilter(Ui.iconColor(context, "miniapp:" + app.id, Ui.fg(context))) },
                    LinearLayout.LayoutParams(Ui.dp(context, 30), Ui.dp(context, 30)))
                addView(Ui.text(context, app.label, Ui.T.CAPTION, lines = 2).apply {
                    gravity = Gravity.CENTER; typeface = Ui.sansMedium(context); setPadding(Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4), 0)
                }, Ui.lp())
                setOnClickListener { if (signedIn) app.open(this@ChatActivity) else Auth(this@ChatActivity).begin(this@ChatActivity) }
                if (MiniAppImport.offered(this@ChatActivity) && app.id.startsWith("file-")) setOnLongClickListener {
                    MiniAppImport.menu(this@ChatActivity, app.id, app.label) { refreshGrid() }; true }
                Ui.bounce(this)
            }
            grid.addView(tile)
        }
    }

    /** The conversation as Markdown or PDF (ConversationExport), through the share sheet. */
    private fun exportConversation() {
        val snapshot = conversation
        Popup(this).setTitle(R.string.airanis_export)
            .setItems(arrayOf(getString(R.string.airanis_export_markdown), getString(R.string.airanis_export_pdf))) { _, which ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val file = runCatching {
                        if (which == 1) org.airanis.core.ConversationExport.writePdf(this@ChatActivity, snapshot)
                        else org.airanis.core.ConversationExport.writeMarkdown(this@ChatActivity, snapshot)
                    }.getOrNull()
                    withContext(Dispatchers.Main) {
                        if (file != null) org.airanis.core.ConversationExport.share(this@ChatActivity, file, if (which == 1) "application/pdf" else "text/markdown")
                        else toast(R.string.airanis_unavailable)
                    }
                }
            }.show()
    }

    // ---- sending -----------------------------------------------------------------------------------------------

    private fun sendMessage(text: String = written()) {
        if (text.isEmpty() && pendingImages.isEmpty() && pendingFiles.isEmpty()) return
        if (!Auth(this).isSignedIn) { Auth(this).begin(this); return }
        if (actionMode && text.isNotEmpty()) { startAction(text); return }
        if (inviting || commandFirst(text)) return
        if (!bringIn(text)) deliver(text)
    }

    /** Sends [text] in the conversation as it is shared now. */
    private fun deliver(text: String) {
        // A corrected message replaces the original: what followed it goes, the answer is written again.
        editingIndex?.let { i -> if (i in conversation.messages.indices) conversation = conversation.copy(messages = conversation.messages.take(i)) }
        finishEdit()
        val media = pendingMedia.mapNotNull { m ->
            runCatching { ChatMedia.keep(this, conversation.id, m.name, m.bytes, conversation.temporary) }.getOrNull() }
        val shared = !conversation.temporary && Sharing.isShared(this, conversation)
        val me = if (shared) Sharing.me(this) else ""
        val inside = if (shared) Sharing.everyone(this, conversation, people).filter { !it.outside } else emptyList()
        val part = pendingZone          // of the last picture
        val images = if (part == null) pendingImages else pendingImages - part.image + part.image
        val user = Message("user", text, images, zone = part?.zone, files = pendingFiles, documents = pendingDocuments.joinToString("\n\n"), media = media,
            authorId = me, authorName = if (me.isEmpty()) "" else Auth(this).profile?.name.orEmpty(),
            mentions = Sharing.reach(Sharing.mentioned(text, inside), me),
            command = if (mayCommand()) Commands.named(text, Commands.list().orEmpty())?.id.orEmpty() else "")
        // "@Noémie …" to begin with: for her, the assistant does not answer.
        val forSomeone = shared && pendingImages.isEmpty() && pendingFiles.isEmpty() && Sharing.addressed(text, inside)
        pendingRaw.forEach { (name, bytes) -> ConversationFiles.add(this, conversation.id, name, bytes) }
        val title = conversation.title.ifBlank { text.lineSequence().first().take(48).ifBlank { pendingFiles.firstOrNull() ?: getString(R.string.airanis_image) } }
        if (forSomeone) {
            conversation = conversation.copy(title = title, messages = conversation.messages + user, updatedAt = System.currentTimeMillis())
            input.setText("")
            saveConversation(); renderDrawer()
            return
        }
        // A mini-app's chat led by a tool (responder): the message goes to it, never to the model.
        conversation.extra.optJSONObject("miniapp")?.optJSONObject("responder")?.takeIf { it.optString("tool").contains('.') && text.isNotEmpty() }?.let { r ->
            conversation = conversation.copy(title = title, messages = conversation.messages + Message("user", text, media = media), updatedAt = System.currentTimeMillis())
            input.setText(""); clearAttachments()
            answerByTool(r, text)
            return
        }
        // The phone's own model answers (no network, or chosen in Settings): text only, no tools.
        if (org.airanis.core.LocalModel.answersHere(this)) {
            conversation = conversation.copy(title = title, messages = conversation.messages.map { if (it.queued) it.copy(queued = false) else it } + user,
                updatedAt = System.currentTimeMillis())
            input.setText(""); clearAttachments()
            answerHere()
            return
        }
        // No network: the message waits in the conversation and goes (with its answer) when the network is back.
        if (!Airanis.config.local && !org.airanis.core.Net.online(this)) {
            if (conversation.temporary) { toast(R.string.airanis_offline_temporary); return }
            conversation = conversation.copy(title = title, messages = conversation.messages + user.copy(queued = true), updatedAt = System.currentTimeMillis())
            store.save(conversation)
            org.airanis.core.Outbox.chat(this, conversation.id, images, part?.zone)
            input.setText(""); clearAttachments()
            toast(R.string.airanis_offline_queued)
            render(); renderDrawer()
            return
        }
        // Online again: what waited is sent with this message.
        conversation = conversation.copy(title = title, messages = conversation.messages.map { if (it.queued) it.copy(queued = false) else it } + user,
            updatedAt = System.currentTimeMillis())
        input.setText(""); clearAttachments()
        answer()
    }

    /** Which answer the screen is writing: one that started before belongs to a chat no longer shown, and must not touch
     *  the one that is. */
    @Volatile private var answering = 0

    /** The question is kept at once: Android may close the app before the answer ends. (A Regenerate keeps the former
     *  answer in the store until the new one is there.) */
    private fun keepQuestion() {
        if (conversation.temporary || (replaced != null && !Sharing.isShared(this, conversation))) return
        store.save(conversation)
        renderDrawer()
    }

    /** An answer that ended after its chat left the screen: added to the kept copy, if it still waits for one. */
    private fun keepAside(id: String, questions: Int, m: Message) {
        val kept = store.get(id) ?: return
        if (kept.messages.size != questions || kept.messages.last().role != "user") return
        store.save(kept.copy(messages = kept.messages + m, updatedAt = System.currentTimeMillis()))
        renderDrawer()
    }

    /** The answer this chat was waiting for when it left the screen, read from the server. */
    private fun resumeAnswer() {
        val last = conversation.messages.lastOrNull() ?: return
        if (last.role != "user" || last.queued || isSending() || conversation.temporary || Airanis.config.local) return
        org.airanis.core.Answers.turn(this, conversation.id, conversation.messages.size)?.let { answer(resumed = it) }
    }

    /** Asks the harness for an answer to the conversation as it is, and streams it into a new message. [resumed]: the
     *  answer it already began, read instead of asked again. */
    private fun answer(resumed: String? = null) {
        followAnswer = true
        val ticket = ++answering
        val id = conversation.id
        val temporary = conversation.temporary
        val again = replaced != null
        if (resumed == null) keepQuestion()
        if (resumed == null && !temporary) {
            lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
        }
        val before = conversation.messages
        val told = before.lastOrNull { it.role == "user" }?.takeIf { it.command.isNotEmpty() }
        // A command is never signed: it begins with "/".
        val history = Sharing.spoken(this, conversation, before).let { l -> if (told == null) l else l.mapIndexed { i, m -> if (before[i] === told) told else m } }
        val shared = Sharing.isShared(this, conversation)
        conversation = conversation.copy(messages = conversation.messages + Message("assistant", ""))
        adapter.status = getString(R.string.airanis_status_thinking)
        // In a project: its memory (which holds its library), its instructions, its default tools and thinking.
        val turn = org.airanis.core.ChatTurn.prepare(this, conversation, options)
        val opts = turn.options
        val memories = turn.memories
        val instructions = turn.instructions
        val project = conversation.projectId
        job = lifecycleScope.launch(Dispatchers.IO) {
            val buffer = StringBuilder()
            val made = mutableListOf<org.airanis.core.Creation>()
            val called = mutableListOf<org.airanis.core.ToolCall>()
            val shown = mutableListOf<org.airanis.core.Widget>()
            var failed: String? = null
            var sent = ""
            try {
                val files = runCatching { ConversationFiles.payload(this@ChatActivity, conversation.id) }.getOrNull()
                val command = if (resumed != null) null else told?.let { Commands.call(it.command, before, files, shared) }
                val research = resumed == null && command == null && researchNext.also { researchNext = false }
                val onEvent = handle@{ event: HarnessApi.Event ->
                    if (ticket != answering) return@handle            // another chat is on screen
                    when (event) {
                        is HarnessApi.Event.Text -> { buffer.append(event.text); update(buffer.toString(), null) }
                        is HarnessApi.Event.Status -> if (event.status == "sent") sent = event.detail else update(buffer.toString(), when (event.status) {
                            "tool" -> getString(R.string.airanis_status_tool, event.detail.substringBefore('.'))
                            "research" -> event.detail.ifBlank { getString(R.string.airanis_status_thinking) }
                            "compressing" -> getString(R.string.airanis_status_compressing)
                            "reconnecting" -> getString(R.string.airanis_status_reconnecting)
                            "anonymized" -> getString(R.string.airanis_status_anonymized, event.detail.toIntOrNull() ?: 0)
                            else -> getString(R.string.airanis_status_thinking)
                        })
                        is HarnessApi.Event.Failed -> failed = event.message
                        is HarnessApi.Event.Called -> called += event.call
                        is HarnessApi.Event.Shown -> { shown += event.widget; showWidgets(shown.toList()) }
                        is HarnessApi.Event.Ask -> asked = event
                        is HarnessApi.Event.Device -> device.run(event.action)
                        is HarnessApi.Event.Done -> if (!temporary) org.airanis.core.ContextGauge.save(this@ChatActivity, id, event.context)
                        is HarnessApi.Event.Made -> {
                            made += event.creation; showMade(made.toList())
                            // A new version of an Office document: the next request works on it.
                            if (ConversationFiles.wanted(event.creation.filename)) runCatching {
                                ConversationFiles.add(this@ChatActivity, id, event.creation.filename,
                                    org.airanis.core.Files.download(event.creation.attachment))
                            }
                        }
                    }
                }
                if (resumed != null) HarnessApi.resume(resumed, { ticket == answering && !isDestroyed }, onEvent)
                else HarnessApi.chat(history, opts, memories, instructions, conversationId = if (temporary) "" else id,
                    files = files, research = research, projectId = if (temporary) "" else project.orEmpty(), command = command,
                    onTurn = { if (!temporary && !again) org.airanis.core.Answers.put(this@ChatActivity, id, it, before.size) },
                    onCall = { call = it }, onEvent = onEvent)
            } catch (e: Exception) {
                if (call?.isCanceled() != true) failed = e.message ?: e.javaClass.simpleName
            }
            withContext(Dispatchers.Main) {
                val text = buffer.toString().ifBlank { if (failed != null) getString(R.string.airanis_answer_failed, failed) else "" }
                if (ticket != answering) {
                    // Without a server, what was written is all there will be; else the answer is read when the chat opens again.
                    if (Airanis.config.local && !temporary && !again && (buffer.isNotBlank() || made.isNotEmpty()))
                        keepAside(id, before.size, Message("assistant", text, creations = made.toList(), tools = called.toList(), widgets = shown.toList(), sent = sent))
                    return@withContext
                }
                org.airanis.core.Answers.remove(this@ChatActivity, id)
                val msgs = conversation.messages.dropLast(1) + withEarlier(
                    if (text.isBlank() && made.isEmpty() && shown.isEmpty()) null
                    else Message("assistant", text, failed = failed != null && buffer.isBlank(), creations = made.toList(),
                        tools = called.toList(), widgets = shown.toList(), sent = sent))
                conversation = conversation.copy(messages = msgs, updatedAt = System.currentTimeMillis())
                adapter.status = ""
                call = null
                job = null
                store.save(conversation)
                render()
                if (failed == null && text.isNotBlank()) readLastIfAuto()
                launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { showNews() } }
                asked?.let { a -> asked = null; if (failed == null) deviceAsked(a) }
            }
        }
        render()
    }

    /** The answer of a mini-app's own tool ("responder"), which leads and filters the conversation itself. */
    private fun answerByTool(r: JSONObject, text: String) {
        followAnswer = true
        val ticket = ++answering
        val id = conversation.id
        val questions = conversation.messages.size
        val temporary = conversation.temporary
        keepQuestion()
        conversation = conversation.copy(messages = conversation.messages + Message("assistant", ""))
        adapter.status = getString(R.string.airanis_status_thinking)
        job = lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching {
                val (group, tool) = r.optString("tool").split(".", limit = 2).let { it[0] to it[1] }
                val args = JSONObject((r.optJSONObject("args") ?: JSONObject()).toString()).put("message", text)
                // The characters added to the scene (Cast), for a chat that offers them.
                conversation.extra.optJSONObject("miniapp")?.takeIf { it.optBoolean("cast") }?.let { args.put("cast", it.optString("cast_text")) }
                HarnessApi.toolCall(group, tool, args)
            }
            withContext(Dispatchers.Main) {
                val (answer, widgets) = got.getOrElse { getString(R.string.airanis_answer_failed, it.message ?: it.javaClass.simpleName) to emptyList() }
                if (ticket != answering) {
                    if (!temporary) keepAside(id, questions, Message("assistant", answer, failed = got.isFailure, widgets = widgets))
                    return@withContext
                }
                conversation = conversation.copy(messages = conversation.messages.dropLast(1) +
                    Message("assistant", answer, failed = got.isFailure, widgets = widgets), updatedAt = System.currentTimeMillis())
                adapter.status = ""
                job = null
                store.save(conversation)
                render()
                if (got.isSuccess && answer.isNotBlank()) readLastIfAuto()
                launch(Dispatchers.IO) { runCatching { store.sync() } }
            }
        }
        render()
    }

    /** An answer of the phone's own model (LocalModel), streamed like the server's. */
    private var answeringHere = false

    private fun answerHere() {
        answeringHere = true
        followAnswer = true
        val ticket = ++answering
        val id = conversation.id
        val questions = conversation.messages.size
        val temporary = conversation.temporary
        val again = replaced != null
        keepQuestion()
        val history = Sharing.spoken(this, conversation, conversation.messages)
        conversation = conversation.copy(messages = conversation.messages + Message("assistant", ""))
        adapter.status = getString(R.string.airanis_status_thinking)
        val turn = org.airanis.core.ChatTurn.prepare(this, conversation, options)
        val system = listOf(getString(R.string.airanis_local_system), turn.options.instructions, turn.instructions)
            .filter { it.isNotBlank() }.joinToString("\n\n")
        job = lifecycleScope.launch(Dispatchers.IO) {
            val buffer = StringBuilder()
            var failed: String? = null
            val repeats = org.airanis.core.ToolText.Repeats()
            try {
                org.airanis.core.LocalModel.answer(this@ChatActivity, system, history,
                    onLoading = { update(buffer.toString(), getString(R.string.airanis_local_loading)) }) { piece ->
                    buffer.append(repeats.feed(piece)); update(buffer.toString(), null)
                    if (repeats.stuck) job?.cancel()          // going round in circles: what was written stays
                }
                buffer.append(repeats.finish())
            } catch (e: kotlinx.coroutines.CancellationException) {
                // stopped: what was written stays
            } catch (e: Throwable) {
                failed = e.message ?: e.javaClass.simpleName
            }
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                val text = buffer.toString().ifBlank { if (failed != null) getString(R.string.airanis_answer_failed, failed) else "" }
                if (ticket != answering) {
                    if (!temporary && !again && buffer.isNotBlank()) keepAside(id, questions, Message("assistant", text, local = true))
                    return@withContext
                }
                conversation = conversation.copy(messages = conversation.messages.dropLast(1) +
                    if (text.isBlank()) emptyList() else listOf(Message("assistant", text, failed = failed != null && buffer.isBlank(), local = true)),
                    updatedAt = System.currentTimeMillis())
                adapter.status = ""
                job = null
                answeringHere = false
                store.save(conversation)
                render()
            }
        }
        render()
    }

    /** The answer being written: shown at most every [UPDATE_MS], not at each piece received (each showing lays out
     *  the whole answer's Markdown again, so a long answer slowed the phone down more and more). */
    private fun update(text: String, status: String?) {
        synchronized(this) {
            pendingText = text
            if (status != null) pendingStatus = status
            if (updateQueued) return
            updateQueued = true
        }
        list.postDelayed({
            val (t, st) = synchronized(this) { updateQueued = false; (pendingText to pendingStatus).also { pendingStatus = null } }
            if (st != null) adapter.status = st
            val msgs = conversation.messages
            if (msgs.isEmpty() || t == null || !isSending() || msgs.last().role != "assistant") return@postDelayed
            conversation = conversation.copy(messages = msgs.dropLast(1) + msgs.last().copy(content = t))
            adapter.messages = conversation.messages
            adapter.notifyItemChanged(conversation.messages.size - 1, MessageAdapter.TEXT_ONLY)
            followIfAllowed()
        }, UPDATE_MS)
    }
    private var pendingText: String? = null
    private var pendingStatus: String? = null
    private var updateQueued = false

    /** The list follows the answer being written unless the person scrolled away. To the very bottom (scrollBy), not
     *  to the top of the last cell (scrollToPosition), which pulled a long answer back to its start. */
    private var followAnswer = true

    private fun followIfAllowed() {
        if (!followAnswer) return
        list.post { if (followAnswer) list.scrollBy(0, Int.MAX_VALUE) }
    }

    /** Files the tools made, under the answer being written. */
    private fun showMade(made: List<org.airanis.core.Creation>) = runOnUiThread {
        val msgs = conversation.messages
        if (msgs.isEmpty()) return@runOnUiThread
        conversation = conversation.copy(messages = msgs.dropLast(1) + msgs.last().copy(creations = made))
        adapter.messages = conversation.messages
        adapter.notifyItemChanged(conversation.messages.size - 1)
        followIfAllowed()
    }

    private fun showWidgets(shown: List<org.airanis.core.Widget>) = runOnUiThread {
        val msgs = conversation.messages
        if (msgs.isEmpty()) return@runOnUiThread
        conversation = conversation.copy(messages = msgs.dropLast(1) + msgs.last().copy(widgets = shown))
        adapter.messages = conversation.messages
        adapter.notifyItemChanged(conversation.messages.size - 1)
        followIfAllowed()
    }

    private var player: android.media.MediaPlayer? = null

    /** Plays a sound a tool made, under its answer; a second touch stops it. */
    private fun play(k: org.airanis.core.Creation) {
        val again = adapter.playing == k.id
        stopPlaying()
        if (again) return
        adapter.playing = k.id; adapter.notifyDataSetChanged()
        lifecycleScope.launch(Dispatchers.IO) {
            val f = runCatching { org.airanis.core.Files.cached(this@ChatActivity, k.filename, org.airanis.core.Files.download(k.attachment)) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (adapter.playing != k.id) return@withContext
                val p = f?.let { file -> runCatching { android.media.MediaPlayer().apply {
                    setDataSource(file.path); setOnCompletionListener { stopPlaying() }; prepare(); start() } }.getOrNull() }
                if (p == null) { toast(R.string.airanis_unavailable); stopPlaying() } else player = p
            }
        }
    }

    /** Plays a file of the phone under [id] (the adapter shows Stop on it); a second touch stops it. */
    private fun playFile(id: String, file: java.io.File) {
        val again = adapter.playing == id
        stopPlaying()
        if (again) return
        val p = runCatching { android.media.MediaPlayer().apply {
            setDataSource(file.path); setOnCompletionListener { stopPlaying() }; prepare(); start() } }.getOrNull()
        if (p == null) { toast(R.string.airanis_unavailable); return }
        player = p
        adapter.playing = id; adapter.notifyDataSetChanged(); renderAttachments()
    }

    /** A sound attached but not sent yet: written to the cache to be played. */
    private fun playPending(m: PendingMedia) {
        val f = java.io.File(cacheDir, "pending-sound.${m.name.substringAfterLast('.', "mp3")}")
        if (adapter.playing != "pending:${m.name}") runCatching { f.writeBytes(m.bytes) }
        playFile("pending:${m.name}", f)
    }

    private fun stopPlaying() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        if (adapter.playing.isNotEmpty()) { adapter.playing = ""; adapter.notifyDataSetChanged(); renderAttachments() }
    }

    override val leavesNothing: Boolean get() = conversation.temporary

    /** Everything of the conversation that opens full screen, sent or made, in its order. */
    override fun mediaPages(): List<MediaPage> = conversation.messages.flatMapIndexed { i, m ->
        listOfNotNull(m.image.takeIf { it.isNotBlank() }?.let { MediaPage(it, "", "image/*", it) }) +
            m.media.filter { !ChatMedia.isAudio(it) }.map { java.io.File(it) }.filter { it.exists() }.map { f ->
                MediaPage(f.path, f.name, if (ChatMedia.isVideo(f.path)) "video/*" else "image/*") { f.readBytes() }
            } +
            (if (m.role == "user") MessageAdapter.documents(m) else emptyList()).mapIndexed { n, (name, text) ->
                MediaPage("sent:$i:$n", name.substringBeforeLast('.') + ".txt", "text/plain") { text.toByteArray() }          // the phone keeps the text read in it, not the file
            } +
            m.widgets.flatMap { Widgets.pages(it) } +
            m.creations.map { k -> MediaPage(k.attachment, k.filename, k.type, redo = k.redoText()) { org.airanis.core.Files.download(k.attachment) } }
    }

    /** A picture opens here, full screen; [elsewhere]: in another app of the phone, as asked from the menu. */
    private fun openCreation(k: org.airanis.core.Creation, elsewhere: Boolean = false) {
        if (!elsewhere && MediaViewer.openIn(this, k.attachment)) return
        lifecycleScope.launch(Dispatchers.IO) {
            val f = runCatching { org.airanis.core.Files.cached(this@ChatActivity, k.filename, org.airanis.core.Files.download(k.attachment)) }.getOrNull()
            withContext(Dispatchers.Main) { if (f == null) toast(R.string.airanis_unavailable) 
                else if (elsewhere) org.airanis.core.Files.open(this@ChatActivity, f, k.type) else org.airanis.core.Files.view(this@ChatActivity, f, k.type) }
        }
    }

    /** A long press on a creation: copy its reference (#audio-c3po-4f2a) or put it in the message, save it in the phone's Download folder, open it
     *  in another app, or share it. */
    private fun keepCreation(k: org.airanis.core.Creation) {
        Sheet.show(this, k.title.ifBlank { k.filename }, listOf(
            Sheet.item(getString(R.string.airanis_reference_copy, k.code), R.drawable.airanis_ic_copy) { k.copyCode(this) },
            Sheet.item(getString(R.string.airanis_reference_insert), R.drawable.airanis_ic_edit) {
                val at = input.selectionStart.coerceAtLeast(0)
                val before = input.text.substring(0, at)
                val piece = (if (before.isNotEmpty() && !before.endsWith(" ")) " " else "") + k.code + " "
                input.text.insert(at, piece); input.requestFocus()
            },
            Sheet.item(getString(R.string.airanis_save_to_phone), R.drawable.airanis_ic_download) { saveCreation(k) },
            Sheet.item(getString(R.string.airanis_open_with), R.drawable.airanis_ic_fullscreen) { openCreation(k, elsewhere = true) },
            Sheet.item(getString(R.string.airanis_share), R.drawable.airanis_ic_share) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val f = runCatching { org.airanis.core.Files.cached(this@ChatActivity, k.filename, org.airanis.core.Files.download(k.attachment)) }.getOrNull()
                    withContext(Dispatchers.Main) { if (f == null) toast(R.string.airanis_unavailable) else org.airanis.core.Files.share(this@ChatActivity, f, k.type) }
                }
            },
        ))
    }

    /** One picture of a series kept: the others leave the answer, not the Creations. */
    private fun keepOfSeries(k: org.airanis.core.Creation) {
        if (isSending()) return
        conversation = conversation.copy(messages = conversation.messages.map { m ->
            if (m.creations.any { it.id == k.id }) m.copy(creations = org.airanis.core.Creation.keeping(m.creations, k)) else m })
        saveConversation()
        toast(R.string.airanis_series_kept)
    }

    private var saving: ByteArray? = null

    private fun saveCreation(k: org.airanis.core.Creation) {
        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = runCatching { org.airanis.core.Files.download(k.attachment) }.getOrNull()
            val saved = bytes?.let { b -> runCatching { ChatMedia.saveToPhone(this@ChatActivity, k.filename, k.type, b) }.getOrNull() }
            withContext(Dispatchers.Main) {
                when {
                    bytes == null || saved == null -> toast(R.string.airanis_save_failed)
                    saved -> Notice.makeText(this@ChatActivity, getString(R.string.airanis_saved_in,
                        getString(R.string.airanis_folder_download)), Toast.LENGTH_LONG).show()
                    else -> { saving = bytes; saveAs.launch(k.filename) }   // Android 9 and older: the person picks where
                }
            }
        }
    }

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val bytes = saving; saving = null
        if (uri == null || bytes == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }.isSuccess
            withContext(Dispatchers.Main) { toast(if (ok) R.string.airanis_saved else R.string.airanis_save_failed) }
        }
    }

    /** A picture, a video or a sound the user attached, kept on the phone: the picture full screen, the video in the
     *  player, the sound played here. */
    private fun openMedia(path: String) {
        val f = java.io.File(path)
        if (!f.exists()) { toast(R.string.airanis_unavailable); return }
        when {
            ChatMedia.isAudio(path) -> playFile(path, f)
            MediaViewer.openIn(this, path) -> Unit
            ChatMedia.isVideo(path) -> org.airanis.core.Files.open(this, f, "video/*")
            else -> RemoteImages.show(this, "file://$path")
        }
    }

    private fun thumbnail(k: org.airanis.core.Creation, view: ImageView) {
        view.tag = k.attachment
        thumbs.get(k.attachment)?.let { view.setImageBitmap(it); return }
        view.setImageDrawable(null)
        lifecycleScope.launch(Dispatchers.IO) {
            val bmp = runCatching {
                val bytes = org.airanis.core.Files.download(k.attachment)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1600) sample *= 2
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull() ?: return@launch
            thumbs.put(k.attachment, bmp)
            withContext(Dispatchers.Main) { if (view.tag == k.attachment) view.setImageBitmap(bmp) }
        }
    }

    /** The answer being written stops here. [forGood]: the person stopped it, and what was written stays; else the chat
     *  leaves the screen, and its answer is read when it opens again ([resumeAnswer]). */
    private fun stop(forGood: Boolean = false) {
        if (forGood) org.airanis.core.Answers.remove(this, conversation.id)
        else { answering++; replaced = null; adapter.status = ""; synchronized(this) { pendingText = null; pendingStatus = null } }
        call?.cancel()
        if (answeringHere) job?.cancel()               // the phone's model: cancelling the coroutine stops it
        job = null
        render()
    }

    // ---- message actions ---------------------------------------------------------------------------------------

    private var reader: Speaker? = null
    private var readingAloud = -1

    /** Reads an answer aloud with the assistant's voice (phone or server), paragraph by paragraph. */
    private fun readAloud(position: Int) {
        reader?.release(); reader = null
        if (readingAloud == position) { readingAloud = -1; return }
        val text = AssistantActivity.spoken(conversation.messages.getOrNull(position)?.content.orEmpty())
        if (text.isBlank()) return
        val parts = ArrayDeque(chunks(text))
        val speaker = Speaker.make(this, lifecycleScope, AssistantSettings(this))
        reader = speaker
        readingAloud = position
        fun next() {
            if (reader !== speaker) return
            val part = parts.removeFirstOrNull() ?: run { speaker.release(); reader = null; readingAloud = -1; return }
            speaker.speak(part) { next() }
        }
        next()
    }

    /** Paragraphs grouped up to ~600 characters: the first is heard quickly, the rest follows. */
    private fun chunks(text: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (p in text.split(Regex("""\n\s*\n|(?<=[.!?…])\s+(?=[A-ZÀ-Ý«])""")).map { it.trim() }.filter { it.isNotEmpty() }) {
            if (cur.isNotEmpty() && cur.length + p.length > 587) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(p)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    override fun onPause() {
        stopDictation()
        stopPlaying()
        resumed = false; Sharing.visible = ""; list.removeCallbacks(follow)
        org.airanis.core.Outbox.onAnswered = null
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        reader?.release(); reader = null; readingAloud = -1
    }

    private fun copyMessage(position: Int) {
        val m = conversation.messages.getOrNull(position) ?: return
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.content))
        toast(R.string.airanis_copied)
    }

    /** The message in a window where any part of it can be selected, then copied or shared with Android's own bar. */
    private fun selectText(position: Int) {
        val m = conversation.messages.getOrNull(position) ?: return
        val text = Ui.text(this, "", Ui.T.BODY).apply {
            setLineSpacing(0f, 1.25f)
            setPadding(Ui.dp(this@ChatActivity, 22), Ui.dp(this@ChatActivity, 12), Ui.dp(this@ChatActivity, 22), Ui.dp(this@ChatActivity, 12))
        }
        if (m.role == "user") text.text = m.content
        else io.noties.markwon.Markwon.builder(this).usePlugin(io.noties.markwon.ext.tables.TablePlugin.create(this)).build()
            .setMarkdown(text, m.content)
        text.setTextIsSelectable(true)
        Popup(this).setTitle(R.string.airanis_select_text)
            .setView(android.widget.ScrollView(this).apply { addView(text) })
            .setPositiveButton(R.string.airanis_copy_all) { _, _ -> copyMessage(position) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Another app (mail, messaging…) receives the message's text. */
    private fun shareMessage(position: Int) {
        val m = conversation.messages.getOrNull(position) ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, conversation.title.ifBlank { getString(R.string.airanis_app_name) })
            .putExtra(Intent.EXTRA_TEXT, m.content), getString(R.string.airanis_share)))
    }

    /** The message as a Markdown file in the vault (works with the vault closed). */
    private fun messageToVault(position: Int) {
        val m = conversation.messages.getOrNull(position) ?: return
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.ROOT).format(java.util.Date())
        val base = conversation.title.ifBlank { getString(R.string.airanis_answer) }.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "message" }
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { org.airanis.core.Vault.add(org.airanis.core.Files.Picked("$base $stamp.md", "text/markdown", m.content.toByteArray()), "chat") }
            val none = (r.exceptionOrNull() as? org.airanis.core.ApiError)?.status == 409
            withContext(Dispatchers.Main) { toast(if (r.isSuccess) R.string.airanis_sent_to_vault else if (none) R.string.airanis_vault_none_yet else R.string.airanis_unavailable) }
        }
    }

    // ---- dictation ---------------------------------------------------------------------------------------------

    /** The remote's voice or search button (a TV): dictation in the message field, as the microphone. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH || keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST) {
            if (event.repeatCount == 0) dictate()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private var dictation: Listener? = null
    private lateinit var mic: ImageView
    private val askMicForDictation = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) dictate() }

    /** The microphone of the message field: what is said is written in the field (the assistant's recognizer). */
    private fun dictate() {
        dictation?.let { stopDictation(); return }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askMicForDictation.launch(android.Manifest.permission.RECORD_AUDIO); return
        }
        val l = Listener.make(this, lifecycleScope, org.airanis.core.AssistantSettings(this).stt)
        dictation = l
        renderMic()
        l.start({ text ->
            runOnUiThread {
                stopDictation()
                if (text.isNotBlank()) {
                    val before = input.text.toString()
                    input.setText(if (before.isBlank()) text else "${before.trimEnd()} $text")
                    input.setSelection(input.text.length)
                }
            }
        }, { runOnUiThread { stopDictation(); toast(R.string.airanis_dictation_failed) } }, { level ->
            runOnUiThread { if (::mic.isInitialized) mic.alpha = 0.6f + level * 0.4f }
        })
    }

    private fun stopDictation() {
        dictation?.let { runCatching { it.stop() }; runCatching { it.release() } }
        dictation = null
        renderMic()
    }

    private fun renderMic() {
        if (!::mic.isInitialized) return
        val on = dictation != null
        mic.background = Ui.pressable(this, Ui.oval(if (on) Ui.accent(this) else android.graphics.Color.TRANSPARENT))
        mic.setColorFilter(if (on) Ui.onPrimary(this) else Ui.muted(this))
        mic.alpha = 1f
        mic.contentDescription = getString(if (on) R.string.airanis_dictation_stop else R.string.airanis_dictation)
    }

    /** What left the phone for this answer (local mode, a third-party API): as the API read it, anonymized. */
    private fun showSent(position: Int) {
        val m = conversation.messages.getOrNull(position)?.takeIf { it.sent.isNotBlank() } ?: return
        SentSheet.show(this, org.airanis.core.SentRequest.parse(m.sent))
    }

    /** The last answer, written again; the earlier ones stay as its other versions (swiped). */
    private fun regenerate(position: Int) {
        if (isSending() || position != conversation.messages.size - 1 || conversation.messages.getOrNull(position)?.role != "assistant") return
        if (conversation.extra.optJSONObject("miniapp")?.has("responder") == true) return
        replaced = conversation.messages.last()
        conversation = conversation.copy(messages = conversation.messages.dropLast(1)); answer()
    }

    /** The answer a Regenerate is replacing: put back if the new one fails, else kept among its versions. */
    private var replaced: Message? = null

    private fun withEarlier(m: Message?): List<Message> {
        val old = replaced.also { replaced = null } ?: return listOfNotNull(m)
        if (m == null || m.failed) return listOf(old)
        val all = old.versions.ifEmpty { listOf(old.content) } + m.content
        return listOf(m.copy(versions = all, version = all.lastIndex))
    }

    /** Another version of the last answer (a swipe, or a touch on « ‹ 2/3 › »). */
    private fun showVersion(position: Int, step: Int) {
        if (isSending() || position != conversation.messages.size - 1) return
        val m = conversation.messages[position]
        if (m.versions.size < 2) return
        conversation = conversation.copy(messages = conversation.messages.dropLast(1) + m.showing(step))
        saveConversation()
    }

    private fun startEdit(position: Int) {
        val m = conversation.messages.getOrNull(position) ?: return
        editingIndex = position
        editBar.text = getString(R.string.airanis_correcting, m.content.replace('\n', ' ').take(60))
        editBar.visibility = View.VISIBLE
        input.setText(m.content); input.setSelection(m.content.length); input.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input, 0)
    }

    private fun finishEdit() { editingIndex = null; if (::editBar.isInitialized) editBar.visibility = View.GONE }

    private fun cancelEdit() { finishEdit(); input.setText("") }

    private fun saveConversation() {
        conversation = conversation.copy(updatedAt = System.currentTimeMillis())
        if (!conversation.temporary) { store.save(conversation); lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { showNews() } } }
        render()
    }

    /** The discussion starts again from this message of the user: what follows is deleted. */
    private fun resumeHere(position: Int) {
        val after = conversation.messages.size - position - 1
        Popup(this).setTitle(R.string.airanis_resume_here_title)
            .setMessage(resources.getQuantityString(R.plurals.airanis_resume_here_message, after, after))
            .setPositiveButton(R.string.airanis_resume_here) { _, _ ->
                if (isSending() || position >= conversation.messages.size) return@setPositiveButton
                conversation = conversation.copy(messages = conversation.messages.take(position + 1)); saveConversation()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Goes on from this message in a new conversation; the one on screen stays as it is. */
    private fun branch(position: Int) {
        if (isSending() || position !in conversation.messages.indices) return
        val from = conversation
        val next = from.branch(position, Sharing.isShared(this, from), Sharing.me(this))
        // Two conversations of the same name in the drawer: the new one is numbered.
        val name = from.title.replace(Regex(" \\(\\d+\\)$"), "")
        val titles = store.list().map { it.title }.toSet()
        remember()
        clearAttachments()
        if (editingIndex != null) cancelEdit()
        conversation = if (name.isBlank()) next else next.copy(title = generateSequence(2) { it + 1 }.map { "$name ($it)" }.first { it !in titles })
        saveConversation(); renderDrawer()
        toast(R.string.airanis_branched)
    }

    /** This message of the user and the answer that follows it. */
    private fun deleteMessage(position: Int) {
        Popup(this, danger = true).setMessage(R.string.airanis_delete_message_confirm)
            .setPositiveButton(R.string.airanis_delete) { _, _ ->
                val msgs = conversation.messages
                if (isSending() || position !in msgs.indices) return@setPositiveButton
                var end = position
                while (end + 1 < msgs.size && msgs[end + 1].role != "user") end++
                conversation = conversation.copy(messages = msgs.take(position) + msgs.drop(end + 1))
                if (editingIndex != null) cancelEdit()
                saveConversation()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun messageMenu(position: Int) {
        conversation.messages.getOrNull(position) ?: return
        Sheet.sections(this, getString(R.string.airanis_message), sheetSections("message", position))
    }

    // ---- options -----------------------------------------------------------------------------------------------

    /** The "+" menu of the composer (menus.json "composer"): by default attach, way of answering,
     *  conversation. The model and its settings are in Settings. */
    private fun composerMenu() {
        options = ChatOptions.load(this)
        Sheet.sections(this, getString(R.string.airanis_add), sheetSections("composer"))
    }

    private fun sheetSections(name: String, position: Int = -1): List<Pair<CharSequence?, List<Sheet.Item>>> =
        Menus.sections(this, name).map { it.title(this) to it.items.mapNotNull { e -> menuItem(e, position) } }

    /**
     * One entry of a menu, from menus.json: its label, icon and what it does, or null when it does not apply here
     * (rename without a conversation, answer again on a message that is not the last answer…) or to this profile.
     */
    private fun menuItem(e: Menus.Entry, position: Int = -1): Sheet.Item? {
        val profile = Auth(this).profile?.profile ?: "user"
        if (!e.visibleFor(profile)) return null
        val m = conversation.messages.getOrNull(position)
        val saved = conversation.messages.isNotEmpty() && !conversation.temporary
        val own = saved && !conversation.isTheirs            // someone else's is theirs to name, move and delete
        val written = m?.role == "user" && adapter.author(m) == null        // by this person
        fun item(label: Int, icon: Int, active: Boolean = false, danger: Boolean = false, run: () -> Unit) =
            Sheet.Item(e.label(this, getString(label)), Menus.icon(this, e.icon, icon), active, danger, run = run)
        return when (e.action) {
            "photos" -> item(R.string.airanis_photos, R.drawable.airanis_ic_image) { chooseMedia() }
            "files" -> item(R.string.airanis_files, R.drawable.airanis_ic_file) { pickFile.launch(arrayOf("*/*")) }
            "from_library" -> item(R.string.airanis_from_library, R.drawable.airanis_ic_library) { pickMine.launch(PickFilesActivity.intent(this, "documents")) }
            "from_vault" -> item(R.string.airanis_from_vault, R.drawable.airanis_ic_lock) { pickMine.launch(PickFilesActivity.intent(this, "vault")) }
            "scan" -> item(R.string.airanis_scan, R.drawable.airanis_ic_scan) { askedCode = false; scanner.scan(getString(R.string.airanis_scan_hint)) }
            "think" -> item(R.string.airanis_think, R.drawable.airanis_ic_think, active = options.think) {
                save(options.copy(think = !options.think))
                toast(if (options.think) R.string.airanis_think_on else R.string.airanis_think_off)
            }
            "research" -> item(R.string.airanis_research, R.drawable.airanis_ic_search, active = researchNext) {
                researchNext = !researchNext
                toast(if (researchNext) R.string.airanis_research_on else R.string.airanis_research_off)
            }
            "tools" -> item(R.string.airanis_tools, R.drawable.airanis_ic_tool, active = options.tools.isNotEmpty()) { toolsSheet() }
            "action" -> item(R.string.airanis_action_mode, R.drawable.airanis_ic_action, active = actionMode) {
                actionMode = !actionMode
                toast(if (actionMode) R.string.airanis_action_on else R.string.airanis_action_off)
            }
            "actions" -> item(R.string.airanis_actions, R.drawable.airanis_ic_action) { startActivity(Intent(this, AgentTasksActivity::class.java)) }
            "help" -> item(R.string.airanis_help, R.drawable.airanis_ic_help) { startActivity(Intent(this, HelpActivity::class.java)) }
            "pinned_messages" -> item(R.string.airanis_pinned_messages, R.drawable.airanis_ic_pin) { startActivity(Intent(this, PinnedMessagesActivity::class.java)) }
            "pin_message" -> if (m == null || m.content.isBlank() || conversation.temporary) null
                else item(if (m.pinned) R.string.airanis_unpin else R.string.airanis_pin_message, R.drawable.airanis_ic_pin, active = m.pinned) {
                    conversation = conversation.copy(messages = conversation.messages.mapIndexed { i, x -> if (i == position) x.copy(pinned = !x.pinned) else x })
                    store.save(conversation); render()
                    toast(if (m.pinned) R.string.airanis_unpinned_done else R.string.airanis_pinned_done)
                    lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                }
            "temporary" -> item(R.string.airanis_temporary_chat, R.drawable.airanis_ic_temporary, active = conversation.temporary) {
                // A second touch (top bar) leaves the temporary chat for a new one.
                remember(); if (!conversation.temporary) newChat(temporary = true) else newChat()
            }
            "who_answers" -> if (!Airanis.config.local && !org.airanis.core.LocalModel.ready(this) && !org.airanis.core.CloudApi.ready(this)) null else Sheet.Item(e.label(this, getString(R.string.airanis_who)) + " · " + WhoAnswers.label(this), Menus.icon(this, e.icon, R.drawable.airanis_ic_tune), false, false) { WhoAnswers.choose(this) }
            "chat_app" -> item(R.string.airanis_chat_app_open, R.drawable.airanis_ic_apps) { openChatApp() }
            "new_chat" -> item(R.string.airanis_new_chat, R.drawable.airanis_ic_new_chat) { remember(); newChat() }
            // Always given (the top bar is built once, empty): hidden by render() while there is nothing to erase.
            "erase" -> item(R.string.airanis_erase, R.drawable.airanis_ic_flame, danger = true) { erase() }
            "conversation_menu" -> item(R.string.airanis_conversation, R.drawable.airanis_ic_more) { conversationMenu() }
            "rename" -> if (!own) null else item(R.string.airanis_rename, R.drawable.airanis_ic_edit) { rename() }
            "export" -> if (conversation.messages.isEmpty()) null else item(R.string.airanis_export, R.drawable.airanis_ic_share) { exportConversation() }
            "delete" -> if (!own) null else item(R.string.airanis_delete, R.drawable.airanis_ic_delete, danger = true) { delete(conversation.id) }
            "move" -> if (!own) null else item(R.string.airanis_move_to_project, R.drawable.airanis_ic_move) {
                ConversationActions.move(this, listOf(conversation)) { moved -> moved.firstOrNull()?.let { conversation = it }; render(); renderDrawer() }
            }
            "share_conversation" -> if (!own || Airanis.config.local) null else item(R.string.airanis_share_with, R.drawable.airanis_ic_person) {
                ConversationActions.share(this, conversation) { showNews(); render(); renderDrawer() }
            }
            "to_project" -> if (!own || conversation.projectId != null) null else item(R.string.airanis_make_project, R.drawable.airanis_ic_folder) {
                ConversationActions.toProject(this, conversation) { conversation = it; render(); renderDrawer() }
            }
            "reminders" -> item(R.string.airanis_reminders, R.drawable.airanis_ic_alarm) { startActivity(Intent(this, RemindersActivity::class.java)) }
            "pin" -> if (!own) null else item(if (conversation.pinned) R.string.airanis_unpin else R.string.airanis_pin, R.drawable.airanis_ic_pin,
                active = conversation.pinned) { setPinned(conversation, !conversation.pinned) }
            "archive" -> if (!own) null else item(if (conversation.archived) R.string.airanis_unarchive else R.string.airanis_archive, R.drawable.airanis_ic_archive) {
                setArchived(conversation, !conversation.archived)
            }
            "assistant" -> item(R.string.airanis_assistant, R.drawable.airanis_ic_voice) { AssistantActivity.open(this) }
            "interpreter" -> item(R.string.airanis_interpreter, R.drawable.airanis_ic_translate) { InterpreterActivity.open(this) }
            "jobs" -> item(R.string.airanis_jobs, R.drawable.airanis_ic_jobs) { startActivity(Intent(this, JobsActivity::class.java)) }
            "scheduled" -> item(R.string.airanis_scheduled, R.drawable.airanis_ic_schedule) { startActivity(Intent(this, ScheduledTasksActivity::class.java)) }
            "home_widgets" -> item(R.string.airanis_widgets, R.drawable.airanis_ic_tune) { startActivity(Intent(this, HomeWidgetsActivity::class.java)) }
            "archives" -> item(R.string.airanis_archives, R.drawable.airanis_ic_archive) { startActivity(Intent(this, ArchivedActivity::class.java)) }
            "artifacts" -> item(R.string.airanis_artifacts, R.drawable.airanis_ic_apps) { startActivity(Intent(this, ArtifactsActivity::class.java)) }
            "copy" -> if (m == null) null else item(R.string.airanis_copy, R.drawable.airanis_ic_copy) { copyMessage(position) }
            "select_text" -> if (m == null || m.content.isBlank()) null else item(R.string.airanis_select_text, R.drawable.airanis_ic_copy) { selectText(position) }
            "canvas" -> if (m == null || CanvasActivity.blocks(m.content).isEmpty()) null else item(R.string.airanis_canvas_open, R.drawable.airanis_ic_edit) {
                val blocks = CanvasActivity.blocks(m.content)
                if (blocks.size == 1) canvas.launch(CanvasActivity.intent(this, blocks[0].first, blocks[0].second))
                else Popup(this).setTitle(R.string.airanis_canvas_open)
                    .setItems(blocks.map { (lang, code) -> (lang.ifBlank { "…" }) + " · " + code.lineSequence().firstOrNull().orEmpty().take(50) }.toTypedArray()) { _, i ->
                        canvas.launch(CanvasActivity.intent(this, blocks[i].first, blocks[i].second))
                    }.show()
            }
            "share_message" -> if (m == null || m.content.isBlank()) null else item(R.string.airanis_share, R.drawable.airanis_ic_share) { shareMessage(position) }
            "to_vault" -> if (m == null || m.content.isBlank()) null else item(R.string.airanis_to_vault, R.drawable.airanis_ic_lock) { messageToVault(position) }
            "send_to" -> if (m == null || m.content.isBlank() || !org.airanis.core.Net.online(this)) null
                else item(R.string.airanis_send_to, R.drawable.airanis_ic_share) { SendTo.pick(this, conversation.title, m.content) }
            "read_aloud" -> if (m?.role != "assistant" || m.content.isBlank()) null
                else item(if (readingAloud == position) R.string.airanis_read_aloud_stop else R.string.airanis_read_aloud,
                    R.drawable.airanis_ic_voice, active = readingAloud == position) { readAloud(position) }
            "regenerate" -> if (m?.role != "assistant" || position != conversation.messages.size - 1 || isSending() || !adapter.regenerable) null
                else item(R.string.airanis_regenerate, R.drawable.airanis_ic_refresh) { regenerate(position) }
            "edit" -> if (!written || isSending()) null else item(R.string.airanis_correct, R.drawable.airanis_ic_edit) { startEdit(position) }
            "resume_here" -> if (!written || isSending() || position >= conversation.messages.size - 1) null
                else item(R.string.airanis_resume_here, R.drawable.airanis_ic_refresh) { resumeHere(position) }
            "branch" -> if (m == null || m.queued || conversation.temporary || isSending() || conversation.extra.optJSONObject("miniapp")?.has("responder") == true) null
                else item(R.string.airanis_branch, R.drawable.airanis_ic_branch) { branch(position) }
            "delete_message" -> if (!written || isSending()) null
                else item(R.string.airanis_delete, R.drawable.airanis_ic_delete, danger = true) { deleteMessage(position) }
            "settings" -> item(R.string.airanis_settings, R.drawable.airanis_ic_settings) { startActivity(Intent(this, SettingsActivity::class.java)) }
            "account" -> item(R.string.airanis_account, R.drawable.airanis_ic_person) { accountMenu() }
            "mini_apps" -> item(R.string.airanis_mini_apps, R.drawable.airanis_ic_apps) {
                remember()
                if (conversation.messages.isNotEmpty()) newChat()
                flip(toGrid = true)
            }
            "check_updates" -> item(R.string.airanis_check_updates, R.drawable.airanis_ic_refresh) { Updates.checkNow(this) }
            "projects" -> item(R.string.airanis_projects, R.drawable.airanis_ic_folder) { startActivity(Intent(this, ProjectsActivity::class.java)) }
            "assistants" -> item(R.string.airanis_assistants, R.drawable.airanis_ic_person) { startActivity(Intent(this, AssistantsActivity::class.java)) }
            "library" -> item(R.string.airanis_library, R.drawable.airanis_ic_library) { LibraryActivity.open(this, project?.id) }
            "messages" -> {
                val unread = MessageStore(this).unread()
                Sheet.Item(e.label(this, getString(R.string.airanis_messages)).let { if (unread > 0) "$it ($unread)" else it },
                    Menus.icon(this, e.icon, R.drawable.airanis_ic_message)) { startActivity(Intent(this, MessagesActivity::class.java)) }
            }
            "vault" -> item(R.string.airanis_vault, R.drawable.airanis_ic_lock) { startActivity(Intent(this, VaultActivity::class.java)) }
            "memory" -> item(R.string.airanis_memory, R.drawable.airanis_ic_think) {
                project?.let { MemoryActivity.open(this, it.memoryName, it.name) } ?: MemoryActivity.open(this)
            }
            "email" -> item(R.string.airanis_email, R.drawable.airanis_ic_email) { startActivity(Intent(this, EmailActivity::class.java)) }
            "search" -> item(R.string.airanis_search, R.drawable.airanis_ic_search) { SearchActivity.open(this) }
            "tasks" -> item(R.string.airanis_tasks, R.drawable.airanis_ic_check) { startActivity(Intent(this, TasksActivity::class.java)) }
            "calendar" -> item(R.string.airanis_calendar, R.drawable.airanis_ic_calendar) { startActivity(Intent(this, CalendarActivity::class.java)) }
            "notes" -> item(R.string.airanis_notes, R.drawable.airanis_ic_notes) { startActivity(Intent(this, NotesActivity::class.java)) }
            "add_to_library" -> item(R.string.airanis_add_to_library, R.drawable.airanis_ic_library) { LibraryActivity.open(this, project?.id) }
            "prompt" -> item(R.string.airanis_message, R.drawable.airanis_ic_edit) {
                val text = e.text(this)
                if (e.send) sendMessage(text) else { input.setText(text); input.setSelection(text.length); input.requestFocus() }
            }
            "miniapp" -> item(R.string.airanis_mini_apps, R.drawable.airanis_ic_apps) {
                val native = Airanis.miniApps.firstOrNull { it.id == e.target }
                if (native != null) native.open(this) else lifecycleScope.launch(Dispatchers.IO) {
                    val app = MiniApps.available(this@ChatActivity).firstOrNull { it.id == e.target }
                    withContext(Dispatchers.Main) { if (app != null) app.open(this@ChatActivity) else toast(R.string.airanis_unavailable) }
                }
            }
            "url" -> if (e.target.isBlank()) null else item(R.string.airanis_open, R.drawable.airanis_ic_apps) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(e.target))) }
            }
            else -> null
        }
    }

    /** Tool groups the server offers this person; a touch turns one on or off (remembered). */
    private fun toolsSheet() {
        if (!Auth(this).isSignedIn) { toast(R.string.airanis_sign_in_first); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val groups = runCatching { HarnessApi.toolGroups() }.getOrNull()
            withContext(Dispatchers.Main) {
                when {
                    groups == null -> toast(R.string.airanis_unavailable)
                    groups.isEmpty() -> toast(R.string.airanis_no_tools)
                    else -> Sheet.show(this@ChatActivity, getString(R.string.airanis_tools), groups.map { g ->
                        Sheet.item(g.label, R.drawable.airanis_ic_tool, active = g.id in options.tools) {
                            val on = g.id in options.tools
                            save(options.copy(tools = if (on) options.tools - g.id else options.tools + g.id))
                            toolsSheet()
                        }
                    }, getString(R.string.airanis_tools_hint))
                }
            }
        }
    }

    /** The "⋯" menu of the top bar (menus.json "conversation"). */
    private fun conversationMenu() {
        Sheet.sections(this, title.text, sheetSections("conversation"))
    }

    /** Footer of the drawer: sign in, or who is signed in and sign out. */
    private fun accountMenu() {
        val auth = Auth(this)
        val who = auth.profile
        if (!auth.isSignedIn || who == null) { auth.begin(this); return }
        Sheet.show(this, who.name.ifBlank { who.username }, listOf(
            Sheet.item(getString(R.string.airanis_settings), R.drawable.airanis_ic_settings) { startActivity(Intent(this, SettingsActivity::class.java)) },
            Sheet.item(getString(R.string.airanis_sign_out), R.drawable.airanis_ic_person, danger = true) {
                Popup(this).setMessage(R.string.airanis_sign_out_confirm)
                    .setPositiveButton(R.string.airanis_sign_out) { _, _ -> auth.signOut(); render() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }), getString(R.string.airanis_signed_in_as, who.username, SettingsActivity.profileLabel(this, who.profile)))
    }

    private fun save(o: ChatOptions) { options = o; ChatOptions.save(this, o) }

    /** The characters added to a mini-app's chat (Cast): who they are, what they do, what is kept from whom. */
    private fun editCast() {
        val about = conversation.extra.optJSONObject("miniapp") ?: return
        val field = Ui.field(this, getString(R.string.airanis_cast_hint), about.optString("cast_text")).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4; maxLines = 10; gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        fun keep(t: String) {
            conversation = conversation.copy(extra = JSONObject(conversation.extra.toString())
                .put("miniapp", JSONObject(about.toString()).put("cast_text", t)), updatedAt = System.currentTimeMillis())
            if (conversation.messages.any { it.role == "user" }) {
                store.save(conversation)
                lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
            }
            render()
        }
        Popup(this).setTitle(R.string.airanis_cast).setMessage(R.string.airanis_cast_explain).setView(FrameLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ -> keep(field.text.toString().trim()) }
            .setNeutralButton(R.string.airanis_cast_clear) { _, _ -> keep("") }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun rename() {
        val field = Ui.field(this, getString(R.string.airanis_title), conversation.title)
        Popup(this).setTitle(R.string.airanis_rename).setView(FrameLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val t = field.text.toString().trim()
            if (t.isNotEmpty()) { conversation = conversation.copy(title = t, updatedAt = System.currentTimeMillis()); store.save(conversation); render() }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun changed(c0: Conversation) {
        val c = c0.copy(updatedAt = c0.updatedAt + 1)        // not moved in the lists, but newer for the other phones
        store.save(c)
        if (conversation.id == c.id) conversation = c
        renderDrawer()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
    }

    // Pinning or archiving does not move a conversation to the top: updatedAt stays as it is.
    private fun setPinned(c: Conversation, on: Boolean) { changed(c.copy(pinned = on, archived = if (on) false else c.archived)); toast(if (on) R.string.airanis_pinned_done else R.string.airanis_unpinned_done) }

    private fun setArchived(c: Conversation, on: Boolean) {
        changed(c.copy(archived = on, pinned = if (on) false else c.pinned))
        toast(if (on) R.string.airanis_archived_done else R.string.airanis_unarchived_done)
        if (on && conversation.id == c.id) newChat()
    }

    /** Long press on a conversation of the drawer. */
    private fun conversationRowMenu(c: Conversation) {
        ConversationActions.menu(this, c) { now ->
            when {
                now == null -> if (conversation.id == c.id) newChat()
                conversation.id == c.id -> { if (now.archived) newChat() else conversation = now }
            }
            render(); renderDrawer()
        }
    }

    private fun delete(id: String) {
        Popup(this, danger = true).setMessage(if (Sharing.isShared(this, conversation)) R.string.airanis_delete_shared_confirm else R.string.airanis_delete_confirm)
            .setPositiveButton(R.string.airanis_delete) { _, _ ->
                store.delete(id)
                ConversationFiles.delete(this, id)
                ChatMedia.delete(this, id)
                if (conversation.id == id) newChat()
                renderDrawer()
                lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** The flame: this chat erased completely. A temporary one (never kept anywhere) at once, for a fresh one; a kept
     *  one after a confirmation: here, on the server and the other devices (the store keeps no content), its files,
     *  and what the memories drew from it. */
    private fun erase() {
        val c = conversation
        if (c.messages.isEmpty() || c.isTheirs) return
        if (c.temporary) { newChat(temporary = true); toast(R.string.airanis_erased); return }
        Popup(this, danger = true).setTitle(R.string.airanis_erase).setMessage(R.string.airanis_erase_confirm)
            .setPositiveButton(R.string.airanis_erase_do) { _, _ ->
                val memories = (org.airanis.core.ChatTurn.prepare(this, c, options).memories + Airanis.config.chatMemories()
                    + org.airanis.core.SharedMemories.names(this)).distinct()
                store.delete(c.id)
                ConversationFiles.delete(this, c.id)
                ChatMedia.delete(this, c.id)
                newChat(projectId = c.projectId)
                renderDrawer()
                toast(R.string.airanis_erased)
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { store.sync() }
                    val failed = memories.count { n -> runCatching { org.airanis.core.MemoryApi.forgetConversation(n, c.id) }.isFailure }
                    if (failed > 0) withContext(Dispatchers.Main) { toast(R.string.airanis_erase_memory_failed) }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---- home pins ---------------------------------------------------------------------------------------------

    /** Every entry of the drawer, by its pin key. */
    private fun drawerEntries(): Map<String, Menus.Entry> =
        Menus.sections(this, "drawer.sections").flatMap { it.items }.associateBy { HomePins.key(it) }

    private fun renderPins(show: Boolean) {
        val c = this
        pinsBar.removeAllViews()
        val entries = drawerEntries()
        val items = if (show) pins.keys().mapNotNull { k -> entries[k]?.let { e -> menuItem(e)?.let { e to it } } } else emptyList()
        hasPins = items.isNotEmpty()
        pinsBar.visibility = if (hasPins && pinsOpen) View.VISIBLE else View.GONE
        pinsHandle.visibility = if (hasPins && !pinsOpen) View.VISIBLE else View.GONE
        items.forEach { (e, i) ->
            pinsBar.addView(Ui.column(c).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 7))
                addView(ImageView(c).apply { setImageResource(i.iconRes); setColorFilter(Ui.iconColor(c, e.action, Ui.muted(c))) }, LinearLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22)))
                addView(Ui.text(c, i.label, Ui.T.CAPTION, Ui.muted(c), 1).apply {
                    typeface = Ui.sansMedium(c); textSize = 11.5f; gravity = Gravity.CENTER; setPadding(Ui.dp(c, 2), Ui.dp(c, 3), Ui.dp(c, 2), 0)
                }, Ui.lp())
                contentDescription = i.label
                background = Ui.pressable(c, Ui.round(Ui.surface(c), 50f, c))
                setOnClickListener { showPins(false); i.run() }
                setOnLongClickListener { pinMenu(e, i.label); true }   // unpin: it goes back to the drawer
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    /** Long press on a drawer entry: pin it to the home page, or take it off (4 at most). */
    private fun pinMenu(e: Menus.Entry, label: CharSequence) {
        val key = HomePins.key(e)
        val current = pins.keys()
        val pinned = key in current
        Sheet.show(this, label, listOf(
            Sheet.item(getString(if (pinned) R.string.airanis_unpin_home else R.string.airanis_pin_home), R.drawable.airanis_ic_check, active = pinned) {
                when {
                    pinned -> pins.set(current - key)
                    current.size >= HomePins.MAX -> { Notice.makeText(this, getString(R.string.airanis_pins_full, HomePins.MAX), Toast.LENGTH_LONG).show(); return@item }
                    else -> pins.set(current + key)
                }
                render()
                lifecycleScope.launch(Dispatchers.IO) { runCatching { pins.sync() } }
            }), getString(R.string.airanis_pins_hint, HomePins.MAX))
    }

    // ---- drawer ------------------------------------------------------------------------------------------------

    private var recentExpanded = false      // "See all" touched: every recent conversation, until the drawer closes

    private val drawerPrefs by lazy { getSharedPreferences("airanis_drawer", MODE_PRIVATE) }

    /** [title] followed by a small microphone: a conversation held with the voice assistant. */
    private fun withVoiceMark(title: String): CharSequence {
        val d = ContextCompat.getDrawable(this, R.drawable.airanis_ic_voice)!!.mutate().apply {
            val size = Ui.dp(this@ChatActivity, 15); setBounds(0, 0, size, size); setTint(Ui.muted(this@ChatActivity))
        }
        return SpannableString("$title  ").apply {
            setSpan(ImageSpan(d, ImageSpan.ALIGN_BASELINE), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** A chat opened from a mini-app: its icon before the title (drawer). */
    private fun withMiniAppMark(conv: Conversation, title: CharSequence): CharSequence {
        val app = conv.extra.optJSONObject("miniapp")?.optJSONObject("app") ?: return title
        val d = MiniApps.originIcon(this, app, 15, Ui.muted(this))
        return android.text.SpannableStringBuilder("  ").append(title).apply {
            setSpan(ImageSpan(d, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** A foldable title of the drawer (folded at each start of the app, the choice kept while it runs); true when open. */
    private fun foldHeader(title: CharSequence, key: String): Boolean {
        val c = this
        val open = key in openSections
        drawerList.addView(Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 6))
            addView(drawerTitle(title), LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.text(c, if (open) "−" else "+", Ui.T.HEADLINE, Ui.fg(c)).apply { setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 10), 0) })
            contentDescription = getString(if (open) R.string.airanis_fold else R.string.airanis_unfold, title)
            setOnClickListener { if (open) openSections -= key else openSections += key; renderDrawer() }
        }, Ui.lp())
        return open
    }

    /** Section titles of the drawer: bigger and darker than elsewhere, so they read at a glance. */
    private fun drawerTitle(title: CharSequence) = Ui.text(this, title, Ui.T.HEADLINE, Ui.fg(this), 1).apply {
        typeface = Ui.sansSemi(this@ChatActivity); textSize = 17f; setPadding(Ui.dp(this@ChatActivity, 6), 0, 0, 0)
    }

    private fun renderDrawer() {
        val c = this
        drawerList.removeAllViews()
        drawerList.addView(Ui.row(c).apply {
            setPadding(Ui.dp(c, 6), 0, 0, Ui.dp(c, 12))
            addView(ImageView(c).apply { setImageResource(R.drawable.airanis_logo) }, LinearLayout.LayoutParams(Ui.dp(c, 28), Ui.dp(c, 28)))
            addView(Ui.text(c, getString(R.string.airanis_app_name), Ui.T.TITLE).apply { setPadding(Ui.dp(c, 10), 0, 0, 0) })
            // The app's name: back to the home page (a new chat, the logo side).
            contentDescription = getString(R.string.airanis_home)
            background = Ui.ripple()
            setOnClickListener { drawer.closeDrawers(); goHome() }
        })
        // Search everywhere: the field at the top of the drawer.
        drawerList.addView(Ui.field(c, getString(R.string.airanis_search_hint)).apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH; isSingleLine = true; textSize = 15f
            setOnEditorActionListener { v, _, _ -> drawer.closeDrawers(); SearchActivity.open(this@ChatActivity, v.text.toString().trim()); v.text = ""; true }
        }, Ui.lp().apply { bottomMargin = Ui.dp(c, 6) })
        val onHome = pins.keys().toSet()
        for (section in Menus.sections(c, "drawer.sections")) {
            // An entry pinned under the home page's message bar is there, not here (unpin it there: it comes back).
            val items = section.items.filter { HomePins.key(it) !in onHome }.mapNotNull { e -> menuItem(e)?.let { e to it } }
            if (items.isEmpty()) continue
            val sectionTitle = section.title(c)
            // Titled sections fold (folded at each start of the app): the drawer opens on the conversations.
            val key = "open_" + (section.items.firstOrNull()?.let { HomePins.key(it) } ?: sectionTitle.toString())
            if (sectionTitle == null) drawerList.addView(View(c), Ui.lp(-1, Ui.dp(c, 8)))
            val open = sectionTitle == null || foldHeader(sectionTitle, key)
            if (!open) continue
            drawerList.addView(Ui.group(c, *items.map { (e, i) ->
                Ui.row(c).apply {
                    setPadding(Ui.dp(c, 16), Ui.dp(c, 13), Ui.dp(c, 16), Ui.dp(c, 13))
                    addView(ImageView(c).apply { setImageResource(i.iconRes); setColorFilter(Ui.iconColor(c, e.action, Ui.fg(c))) }, LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)))
                    addView(Ui.text(c, i.label, Ui.T.BODY, lines = 1).apply { setPadding(Ui.dp(c, 14), 0, 0, 0) })
                    background = Ui.ripple()
                    setOnClickListener { drawer.closeDrawers(); i.run() }
                    setOnLongClickListener { pinMenu(e, i.label); true }
                }
            }.toTypedArray()), Ui.lp())
        }
        drawerFooter.removeAllViews()
        Menus.entries(c, "drawer.footer").mapNotNull { e -> menuItem(e)?.let { e to it } }.forEach { (e, i) ->
            drawerFooter.addView(FrameLayout(c).apply {
                contentDescription = i.label
                background = Ui.ripple()
                setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 14))
                addView(ImageView(c).apply { setImageResource(i.iconRes); setColorFilter(Ui.iconColor(c, e.action, Ui.fg(c))) },
                    FrameLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22), Gravity.CENTER))
                setOnClickListener { drawer.closeDrawers(); i.run() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (!Airanis.config.local && Auth(c).isSignedIn) {
            drawerFooter.addView(syncButton(), LinearLayout.LayoutParams(0, -2, 1f))
            showSync(org.airanis.core.Background.syncing.value > 0)
        }
        // The first time, the conversations are read away from the screen (hundreds of files), then the drawer again.
        if (!store.warm) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { store.list() }
                withContext(Dispatchers.Main) { if (store.warm) renderDrawer() }
            }
            return
        }
        val (theirs, all) = store.list().filter { it.isTheirs || !it.archived }.partition { it.isTheirs }
        val byId = projects.list().associateBy { it.id }
        fun rows(list: List<Conversation>) = list.forEach { conv ->
            val title = conv.title.ifBlank { getString(R.string.airanis_new_chat) }
            val marked = withMiniAppMark(conv, if (conv.extra.optString("origin") == "voice") withVoiceMark(title) else title)
            // A chat of a project: the project's label (its color, its name) before the title.
            val project = conv.projectId?.let { byId[it] }
            drawerList.addView(Ui.listRow(c, project?.let { withProjectChip(c, it, marked) } ?: marked,
                DateUtils.getRelativeTimeSpanString(conv.updatedAt).toString()) {
                drawer.closeDrawers(); remember(); stop(); conversation = conv; if (gridShown) flip(toGrid = false); render()
            }.apply {
                background = Ui.pressable(c, Ui.round(Ui.surface(c), 14f, c))
                setOnLongClickListener { conversationRowMenu(conv); true }
            }, Ui.lp())
        }
        val titled = { text: Int -> drawerList.addView(drawerTitle(getString(text)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 20), 0, Ui.dp(c, 8)) }) }
        val mentions = Sharing.mentions(c)
        if (mentions.isNotEmpty()) {
            titled(R.string.airanis_mentioned)
            mentions.take(10).forEach { m ->
                drawerList.addView(Ui.listRow(c, m.excerpt.ifBlank { m.title }, m.author) {
                    drawer.closeDrawers(); remember(); stop()
                    val conv = store.get(m.conversationId)
                    if (conv == null) fetchThenShow(m.conversationId) else { conversation = conv; if (gridShown) flip(toGrid = false); render(); renderDrawer() }
                }.apply { background = Ui.pressable(c, Ui.round(Ui.surface(c), 14f, c)) }, Ui.lp())
            }
        }
        if (theirs.isNotEmpty()) {
            titled(R.string.airanis_shared_with_me)
            theirs.take(if (sharedExpanded) 300 else 5).forEach { conv ->
                drawerList.addView(Ui.listRow(c, conv.title.ifBlank { getString(R.string.airanis_new_chat) }, conv.sharedOwnerName + " · " + DateUtils.getRelativeTimeSpanString(conv.updatedAt)) {
                    drawer.closeDrawers(); remember(); stop(); conversation = conv; if (gridShown) flip(toGrid = false); render()
                }.apply { background = Ui.pressable(c, Ui.round(Ui.surface(c), 14f, c)) }, Ui.lp())
            }
            if (theirs.size > 5 && !sharedExpanded) drawerList.addView(Ui.listRow(c, getString(R.string.airanis_see_all, theirs.size), color = Ui.muted(c)) { sharedExpanded = true; renderDrawer() }, Ui.lp())
        }
        // Pinned messages, shown as they are (never folded): a touch opens their conversation.
        val pinnedMessages = all.flatMap { conv -> conv.messages.filter { it.pinned }.map { conv to it } }
        if (pinnedMessages.isNotEmpty()) {
            drawerList.addView(drawerTitle(getString(R.string.airanis_pinned_messages)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 20), 0, Ui.dp(c, 8)) })
            pinnedMessages.take(5).forEach { (conv, m) ->
                drawerList.addView(Ui.listRow(c, m.content.replace(Regex("[*_`#>]+"), "").replace('\n', ' ').take(90),
                    conv.title.ifBlank { getString(R.string.airanis_new_chat) }) {
                    drawer.closeDrawers(); remember(); stop(); conversation = conv; if (gridShown) flip(toGrid = false); render()
                }.apply { background = Ui.pressable(c, Ui.round(Ui.surface(c), 14f, c)) }, Ui.lp())
            }
            if (pinnedMessages.size > 5) drawerList.addView(Ui.listRow(c, getString(R.string.airanis_see_all, pinnedMessages.size), color = Ui.muted(c)) {
                drawer.closeDrawers(); startActivity(Intent(this, PinnedMessagesActivity::class.java))
            }, Ui.lp())
        }
        val pinnedChats = all.filter { it.pinned }
        if (pinnedChats.isNotEmpty()) { drawerList.addView(drawerTitle(getString(R.string.airanis_pinned_chats)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 20), 0, Ui.dp(c, 8)) }); rows(pinnedChats) }
        val items = all.filter { !it.pinned }
        if (!foldHeader(getString(R.string.airanis_recent), "open_recent")) return
        if (items.isEmpty()) { drawerList.addView(Ui.text(c, getString(R.string.airanis_no_conversations), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), 0, 0, 0) }); return }
        // The last few (Settings › Chat), then "See all": the whole list until the drawer closes.
        val limit = ChatOptions.recentCount(c).takeIf { it > 0 && !recentExpanded } ?: 300
        rows(items.take(limit))
        if (items.size > limit && limit < 300) drawerList.addView(Ui.listRow(c, getString(R.string.airanis_see_all, items.size), color = Ui.muted(c)) {
            recentExpanded = true; renderDrawer()
        }, Ui.lp())
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    /** Images are sent scaled down (longest side 1536 px, JPEG): enough for a model, light on the network. */
    private fun encodeImage(bmp: Bitmap): String {
        val scale = 1536f / maxOf(bmp.width, bmp.height)
        val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        return ByteArrayOutputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it); Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP) }
    }

    private fun toast(res: Int) = Notice.makeText(this, res, Toast.LENGTH_SHORT).show()

    companion object {
        /** Until the first sync since the app started has ended. */
        private var opening = true
        private const val READ_PREFS = "airanis_chat_read_aloud"
        /** Drawer sections opened since the app started: all folded again at the next start. */
        private val openSections = mutableSetOf<String>()
        private const val UPDATE_MS = 80L
        private val AT_NAME = Regex("(^|[^\\p{L}\\p{N}_])@[\\p{L}\\p{N}_]")
        private const val FOLLOW_MS = 8000L      // a shared conversation on screen: how often what the others wrote is looked for
        const val EXTRA_CONVERSATION = "conversation"
        const val EXTRA_PROJECT = "project"
        private const val EXTRA_ASSISTANT = "assistant"
        const val EXTRA_PROMPT = "prompt"
        private const val EXTRA_PART = "part"
        private var part: Highlighted? = null      // on its way to a new chat (too large for an intent)
        const val EXTRA_ABOUT = "about"
        const val EXTRA_HOME = "home"
        const val EXTRA_FROM = "from"
        const val EXTRA_TEMPORARY = "temporary"
        private const val STATE_CONVERSATION = "conversation"
        const val EXTRA_SHARED_FILES = "shared_files"
        const val EXTRA_SHARED_TEXT = "shared_text"
        const val EXTRA_ASK_PHOTO = "ask_photo"
        private val IMAGE_TYPES = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")
        private var pushAsked = false          // once per launch of the app

        /** What another app shared ([ShareActivity]): attached to a new chat (in a project) or to a conversation. */
        fun share(c: android.content.Context, text: String, files: List<String>, conversationId: String?, projectId: String?) {
            val i = chatIntent(c)
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_SHARED_TEXT, text).putStringArrayListExtra(EXTRA_SHARED_FILES, ArrayList(files))
                .putExtra(EXTRA_CONVERSATION, conversationId).putExtra(EXTRA_PROJECT, projectId))
        }

        /** A picture and its highlighted part, with the message being written when [a] is a chat, else in a new one. */
        fun change(a: android.app.Activity, h: Highlighted) {
            if (a is ChatActivity) { a.attachPart(h); return }
            part = h
            a.startActivity(chatIntent(a).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PROMPT, "").putExtra(EXTRA_PART, true).putExtra(EXTRA_TEMPORARY, (a as? MediaPages)?.leavesNothing == true))
        }

        /** A new chat with [text] in the message field (not sent); [temporary]: a temporary chat. */
        fun write(c: android.content.Context, text: String, temporary: Boolean = false) {
            val i = chatIntent(c)
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PROMPT, text).putExtra(EXTRA_TEMPORARY, temporary))
        }

        /**
         * A new chat about something of a mini-app: [about] is {"title", "context" (instructions for the model),
         * "tools" (groups always offered), "memory": "explicit", "greeting": {"text", "image"} (its first answer, the
         * picture above it), "actions": [{"label", "open": a page of the mini-app} | {"label", "restart": true}] (buttons
         * at the head of the chat), "prepare": {"tool": "group.tool", "args"} (called when the chat opens: its answer,
         * JSON, adds "context", "greeting", "actions", "title", "responder")}, "responder": {"tool": "group.tool",
         * "args", "speak": bool} (each message goes to this tool, as "message", instead of the model: a guarded
         * conversation the tool leads and filters; "speak": its answers read aloud, a button to turn it off),
         * "read_aloud": {"key", "default"} (the same button for any chat: answers and greeting read aloud), kept with the conversation
         * (Conversation.extra "miniapp", ChatTurn); [prompt] goes into the message field, not sent.
         */
        /**
         * The app's chat screen (its launcher activity, which may extend this one), aimed at by its component only: the
         * launcher's own intent (MAIN/LAUNCHER) only brings a running app to the front, and its extras are lost.
         */
        private fun chatIntent(c: android.content.Context, back: Boolean = true): Intent {
            val component = c.packageManager.getLaunchIntentForPackage(c.packageName)?.component
                ?: android.content.ComponentName(c, ChatActivity::class.java)
            return Intent().setComponent(component).apply {
                if (c !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // The screen it is opened from closes (CLEAR_TOP): kept, so that back opens it again.
                else if (back && c !is ChatActivity) putExtra(EXTRA_FROM, Intent(c.intent).setComponent(c.componentName).setFlags(0))
            }
        }

        /** Back to the home page (a new chat, the logo side) from any screen: those above the chat close. */
        fun home(c: android.content.Context) {
            c.startActivity(chatIntent(c).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_HOME, true))
        }

        fun discuss(c: android.content.Context, about: JSONObject, prompt: String = "") {
            val i = chatIntent(c)
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ABOUT, about.toString()).putExtra(EXTRA_PROMPT, prompt))
        }

        /** Brings the chat (the app's launcher screen) to the front, on a conversation or a new chat in a project. */
        /** A new chat with this assistant. */
        fun openWith(c: android.content.Context, a: org.airanis.core.Assistant) = c.startActivity(chatIntent(c, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_ASSISTANT, a.kept().toString()))
        fun open(c: android.content.Context, conversationId: String? = null, projectId: String? = null, back: Boolean = true) {
            val i = chatIntent(c, back)
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_CONVERSATION, conversationId).putExtra(EXTRA_PROJECT, projectId))
        }
    }
}
