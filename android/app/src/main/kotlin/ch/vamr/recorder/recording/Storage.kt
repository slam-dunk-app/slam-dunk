package ch.vamr.recorder.recording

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
import androidx.core.content.FileProvider
import ch.vamr.core.Recording
import ch.vamr.dataset.DatasetWriter
import ch.vamr.dataset.StoredZip
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Where recordings live: one dataset folder each, named by when it started
 * (`2026-11-13_14-32-05`), in a shared folder the file manager and a computer over USB can see:
 * `Documents/VAMR Recorder`. Android 10 doesn't let apps write there without a storage permission,
 * so there it's the app's own folder under `Android/data`.
 */
class Storage(private val context: Context) {
    val root: File = if (Build.VERSION.SDK_INT >= 30) {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FOLDER)
    } else {
        File(context.getExternalFilesDir(null), FOLDER)
    }

    private val thumbnails = File(context.filesDir, "thumbnails")
    private val shareDir = File(context.cacheDir, "share")

    /** A new, empty folder name for a recording starting at [wallMs]. */
    fun newRecordingId(wallMs: Long): String {
        val base = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(wallMs), ZoneId.systemDefault()).format(NAME)
        var name = base
        var n = 2
        while (File(root, name).exists()) name = "$base-${n++}"
        return name
    }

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

    fun delete(id: String): Boolean {
        thumbnailFile(id).delete()
        return File(root, id).deleteRecursively()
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

    /**
     * Zips a recording for sharing, into the app's cache (shared through a content URI). The zip
     * stores the dataset folder uncompressed: the bag inside is compressed already. Returns null if
     * there isn't space for it.
     */
    fun zipForShare(id: String): File? {
        clearShares()
        val dir = File(root, id)
        val entries = StoredZip.datasetEntries(dir)
        val size = StoredZip.size(entries)
        shareDir.mkdirs()
        if (StatFs(shareDir.path).availableBytes < size + SHARE_MARGIN) return null
        val zip = File(shareDir, "$id.zip")
        zip.outputStream().buffered(1 shl 20).use { StoredZip.write(it, entries) }
        return zip
    }

    fun clearShares() {
        shareDir.listFiles()?.forEach { it.delete() }
    }

    fun shareIntent(zip: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", zip)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, zip.nameWithoutExtension)
            clipData = ClipData.newRawUri(zip.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null)
    }

    /** Opens the recordings folder in the file manager; false if no app could. */
    fun showFolder(): Boolean {
        val relative = root.relativeTo(Environment.getExternalStorageDirectory()).path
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
        const val FOLDER = "VAMR Recorder"
        private const val TAG = "Storage"
        private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        private const val SHARE_MARGIN = 50_000_000L
        private val NAME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    }
}
