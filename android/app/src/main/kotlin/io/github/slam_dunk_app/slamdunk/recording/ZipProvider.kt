package io.github.slam_dunk_app.slamdunk.recording

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import io.github.slam_dunk_app.dataset.DatasetWriter
import io.github.slam_dunk_app.dataset.StoredZip
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Serves a recording as one zip file, made while the receiving app reads it (behaviour.md,
 * Recordings: Share). Nothing is copied first, so the share sheet comes up at once and sharing
 * needs no free space. The zip's size is exact and known up front, for apps that show progress.
 *
 * `content://<package>.zip/<recording id>.zip`, readable only by apps it was granted to.
 */
class ZipProvider : ContentProvider() {
    private lateinit var storage: Storage

    override fun onCreate(): Boolean {
        storage = Storage(context!!)
        return true
    }

    /** The dataset folder behind [uri], if it's a complete recording. */
    private fun dataset(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (!name.endsWith(SUFFIX)) return null
        val id = name.removeSuffix(SUFFIX)
        // Only plain folder names directly under the recordings folder.
        if (id.isEmpty() || id.startsWith(".") || id.contains('/') || id.contains("..")) return null
        val dir = storage.dir(id)
        return dir.takeIf { it.isDirectory && DatasetWriter.isComplete(it) }
    }

    override fun getType(uri: Uri): String? = if (dataset(uri) != null) MIME else null

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val dir = dataset(uri) ?: return null
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = columns.map { if (it == OpenableColumns.DISPLAY_NAME) dir.name + SUFFIX else StoredZip.size(StoredZip.datasetEntries(dir)) }
        return MatrixCursor(columns, 1).apply { addRow(row) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        val dir = dataset(uri) ?: throw FileNotFoundException(uri.toString())
        if (streams.incrementAndGet() > MAX_STREAMS) {
            streams.decrementAndGet()
            throw FileNotFoundException("too many zips being read at once")
        }
        // Every file is opened now: if the recording is deleted while the zip is read, the zip
        // still comes out whole (an open file stays readable until it's closed).
        val pinned = try {
            StoredZip.pinDataset(dir)
        } catch (e: Exception) {
            streams.decrementAndGet()
            throw FileNotFoundException("can't read ${dir.name}: $e")
        }
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread({
            // A reliable pipe tells the reader whether the writer finished: close() only after the
            // whole zip, closeWithError() otherwise, so a cut-off zip never looks complete.
            try {
                val out = FileOutputStream(write.fileDescriptor).buffered(1 shl 20)
                StoredZip.write(out, pinned.entries)
                out.flush()
                write.close()
            } catch (e: Exception) {
                // The reader went away (cancelled).
                Log.i(TAG, "zip of ${dir.name} not finished: $e")
                runCatching { write.closeWithError(e.message ?: "zip failed") }
            } finally {
                pinned.close()
                streams.decrementAndGet()
            }
        }, "zip-${dir.name}").start()
        return read
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "ZipProvider"
        private const val SUFFIX = ".zip"

        /** Zips being read at once, at most [MAX_STREAMS]: each holds a thread and open files. */
        private val streams = AtomicInteger()
        private const val MAX_STREAMS = 4
        const val MIME = "application/zip"

        fun uri(context: Context, id: String): Uri = Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.zip")
            .appendPath(id + SUFFIX)
            .build()
    }
}
