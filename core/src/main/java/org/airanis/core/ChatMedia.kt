package org.airanis.core

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.UUID

/**
 * Pictures, videos and sounds attached to the user's messages, kept on this phone so the conversation shows them (the server
 * only receives the picture with its message, and the video among the conversation's files). A message names them by
 * path ([Message.media]); on another device the path is missing and nothing is shown. Gone with the conversation.
 */
object ChatMedia {
    private val VIDEO = setOf("mp4", "mov", "webm", "3gp", "mkv")

    private val AUDIO = setOf("mp3", "wav", "m4a", "aac", "ogg", "oga", "opus", "flac", "amr", "weba")

    fun isVideo(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in VIDEO
    fun isAudio(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in AUDIO

    /** The name the file had when attached (kept after the "_" of its stored name), else its stored name. */
    fun displayName(path: String): String = File(path).name.let { n -> n.substringAfter('_', n) }

    private fun folder(c: Context, conversation: String, temporary: Boolean = false): File =
        File(if (temporary) c.cacheDir else c.filesDir, "chat-media/${conversation.replace(Regex("[^\\w-]"), "_")}")

    /** Keeps a picture (JPEG) or a video of a message; returns its path. A temporary chat's: in the cache, which
     *  Android empties. */
    fun keep(c: Context, conversation: String, name: String, bytes: ByteArray, temporary: Boolean = false): String {
        val ext = name.substringAfterLast('.', "jpg").lowercase().take(5)
        val id = UUID.randomUUID().toString().take(12)
        // A sound keeps its name (shown with its player); pictures and videos need none.
        val base = if (isAudio(name)) "${id}_" + File(name).nameWithoutExtension.replace(Regex("[^\\w .()-]"), "_").take(60) else id
        val f = File(folder(c, conversation, temporary).apply { mkdirs() }, "$base.$ext")
        f.writeBytes(bytes)
        return f.path
    }

    /** Every file kept here for a conversation. */
    fun all(c: Context, conversation: String): List<File> = folder(c, conversation).listFiles().orEmpty().filter { it.isFile }.sortedBy { it.lastModified() }

    fun delete(c: Context, conversation: String) {
        folder(c, conversation).deleteRecursively(); folder(c, conversation, true).deleteRecursively()
    }

    /** A frame of a video (at 1 s, else the first), for its thumbnail. Blocking: Dispatchers.IO. */
    fun frame(path: String): Bitmap? = runCatching {
        MediaMetadataRetriever().run {
            try { setDataSource(path); getFrameAtTime(1_000_000) ?: frameAtTime } finally { release() }
        }
    }.getOrNull()

    /**
     * Saves a file in the phone's Download folder (Téléchargements), whatever its kind, [folder] inside it when given
     * (Android 10 and later, no permission needed). Returns false on an older Android: the caller asks where instead.
     */
    fun saveToPhone(c: Context, name: String, mime: String, bytes: ByteArray, folder: String = ""): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val dir = Environment.DIRECTORY_DOWNLOADS
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name.replace(Regex("[/\\\\]"), "_").ifBlank { "airanis" })
            if (mime.isNotBlank()) put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (folder.isBlank()) dir else "$dir/$folder")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = c.contentResolver
        val uri: Uri = r.insert(collection, values) ?: error("not saved")
        try {
            r.openOutputStream(uri)!!.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            r.delete(uri, null, null); throw e
        }
        return true
    }
}
