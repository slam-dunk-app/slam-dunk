package io.github.slam_dunk_app.slamdunk.recording

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.Log
import io.github.slam_dunk_app.core.Recording
import io.github.slam_dunk_app.dataset.DatasetWriter
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Where recordings live: one dataset folder each, named by when it started
 * (`2026-11-13_14-32-05`), in a shared folder the file manager and a computer over USB can see:
 * `Documents/SLAM Dunk`. Android 10 doesn't let apps write there without a storage permission,
 * so there it's the app's own folder under `Android/data`.
 */
class Storage(private val context: Context) {
    val root: File = if (Build.VERSION.SDK_INT >= 30) {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FOLDER)
    } else {
        File(context.getExternalFilesDir(null), FOLDER)
    }

    private val thumbnails = File(context.filesDir, "thumbnails")

    /** A new, empty folder name for a recording starting at [wallMs]. */
    fun newRecordingId(wallMs: Long): String = timeName(wallMs) { File(root, it).exists() }

    fun dir(id: String) = File(root, id)

    /** Complete recordings, newest first. */
    fun list(): List<Recording> {
        val dirs = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
        return dirs.filter(DatasetWriter::isComplete).mapNotNull { dir ->
            val summary = DatasetWriter.readSummary(dir) ?: return@mapNotNull null
            Recording(
                id = dir.name,
                startedAt = startedAt(dir),
                durationMs = summary.durationNs / 1_000_000,
                sizeBytes = summary.bytes,
                thumbnail = thumbnailFile(dir.name).takeIf { it.isFile }?.path,
            )
        }.sortedByDescending { it.startedAt }
    }

    private fun startedAt(dir: File): Long =
        runCatching { LocalDateTime.parse(dir.name.take(19), NAME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
            .getOrDefault(dir.lastModified())

    /**
     * Repairs recordings whose writing was cut off (the app was killed while recording). Deletes
     * those with nothing worth keeping. Returns the ids repaired.
     */
    fun recoverUnfinished(skip: String? = null): List<String> {
        val dirs = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") && f.name != skip }.orEmpty()
        val repaired = ArrayList<String>()
        for (dir in dirs) {
            if (DatasetWriter.isComplete(dir)) continue
            val summary = runCatching { DatasetWriter.recover(dir, ZstdCompression) }.getOrNull()
            if (summary == null) {
                Log.w(TAG, "deleting unrecoverable recording ${dir.name}")
                dir.deleteRecursively()
            } else {
                Log.i(TAG, "recovered ${dir.name}: ${summary.counts}")
                repaired += dir.name
            }
        }
        return repaired
    }

    /**
     * Deleted recordings wait in a hidden folder while they can be brought back, so a deletion
     * holds even if the app is killed before its undo runs out (behaviour.md, Recordings: Undo).
     */
    private val trash = File(root, ".trash")

    /** Deletes a recording, for now: [restore] brings it back, [purge] removes it. */
    fun trash(id: String): Boolean {
        trash.mkdirs()
        return File(root, id).renameTo(File(trash, id))
    }

    fun restore(id: String): Boolean = File(trash, id).renameTo(File(root, id))

    fun purge(id: String) {
        thumbnailFile(id).delete()
        File(trash, id).deleteRecursively()
    }

    /** Removes what an earlier run deleted but couldn't purge, except [keep] (still undoable). */
    fun emptyTrash(keep: String?) {
        trash.listFiles()?.filter { it.name != keep }?.forEach { purge(it.name) }
    }

    /** Bytes free where recordings go. */
    fun availableBytes(): Long = runCatching {
        root.mkdirs()
        StatFs(root.path).availableBytes
    }.getOrDefault(0L)

    fun thumbnailFile(id: String) = File(thumbnails, "$id.png")

    fun saveThumbnail(id: String, bitmap: Bitmap) {
        thumbnails.mkdirs()
        runCatching { thumbnailFile(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    fun loadThumbnail(path: String): Bitmap? = runCatching { BitmapFactory.decodeFile(path) }.getOrNull()

    /** The share sheet for a recording, as one zip made while the receiver reads it ([ZipProvider]). */
    fun shareIntent(id: String): Intent {
        val uri = ZipProvider.uri(context, id)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = ZipProvider.MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, id)
            clipData = ClipData.newRawUri("$id.zip", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null)
    }

    /** Removes zips that versions before [ZipProvider] copied into the cache for sharing. */
    fun removeOldShareCopies() {
        File(context.cacheDir, "share").deleteRecursively()
    }

    /** Opens the recordings folder, or one recording's folder, in the file manager; false if no app could. */
    fun showFolder(id: String? = null): Boolean {
        val folder = if (id == null) root else File(root, id)
        val relative = folder.relativeTo(Environment.getExternalStorageDirectory()).path
        val document = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:$relative")
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(document, DocumentsContract.Document.MIME_TYPE_DIR),
            Intent(Intent.ACTION_VIEW).setDataAndType(document, "resource/folder"),
            Intent(Intent.ACTION_VIEW, DocumentsContract.buildRootUri(EXTERNAL_STORAGE, "primary")),
        )
        for (intent in attempts) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                continue
            } catch (e: SecurityException) {
                continue
            }
        }
        return false
    }

    companion object {
        const val FOLDER = "SLAM Dunk"
        private const val TAG = "Storage"
        private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    }
}

private val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

/** A name for what was made at [wallMs], local time (`2026-11-13_14-32-05`), that isn't [taken] yet. */
fun timeName(wallMs: Long, taken: (String) -> Boolean): String {
    val base = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(wallMs), ZoneId.systemDefault()).format(NAME)
    var name = base
    var n = 2
    while (taken(name)) name = "$base-${n++}"
    return name
}
