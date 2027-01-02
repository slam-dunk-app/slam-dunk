package io.github.slam_dunk_app.slamdunk.calibration

import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.LabeledIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.chooser.ChooserAction
import androidx.core.content.FileProvider
import io.github.slam_dunk_app.calibration.SavedCalibration
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.core.calibrationFileName
import io.github.slam_dunk_app.slamdunk.R
import io.github.slam_dunk_app.slamdunk.recording.timeName
import java.io.File

/**
 * The saved calibrations: one JSON file each, named by when it was saved, in a shared folder next
 * to the recordings' (`Documents/VAMR Calibrations`), so that they outlive the app and can be
 * copied to another phone of the same model.
 */
class CalibrationFiles(private val dir: File) {
    /** Every calibration that can be read, by its id: the file's name without the extension. */
    fun list(): Map<String, SavedCalibration> =
        dir.listFiles { f -> f.isFile && f.extension == EXTENSION }.orEmpty().mapNotNull { f ->
            runCatching { SavedCalibration.parse(f.readText()) }.getOrNull()?.let { f.nameWithoutExtension to it }
        }.toMap()

    /** Writes [calibration] to a new file and returns its id. */
    fun save(calibration: SavedCalibration, wallMs: Long): String {
        dir.mkdirs()
        val id = timeName(wallMs) { file(it).exists() }
        file(id).writeText(calibration.toJson())
        return id
    }

    fun delete(id: String) {
        file(id).delete()
    }

    /**
     * The share sheet for [calibration], as a file named like it. That file is a copy in the cache,
     * which the system clears: the saved ones are named by time, and a factory calibration is in no
     * file. Each has a folder of its own, so that a later one of the same name doesn't replace it
     * while an app still reads it. The sheet has Save too, for a file in a folder of choice.
     */
    fun shareIntent(context: Context, calibration: SavedCalibration): Intent {
        val text = calibration.toJson()
        val folder = File(context.cacheDir, "$SHARED/${Integer.toHexString(text.hashCode())}").apply { mkdirs() }
        val copy = File(folder, calibrationFileName(calibration.name)).apply { writeText(text) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.calibrations", copy)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, calibration.name)
            clipData = ClipData.newRawUri(copy.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val save = SaveCalibrationActivity.intent(context, uri, copy.name)
        return Intent.createChooser(send, null).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val tap = PendingIntent.getActivity(context, 0, save, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val action = ChooserAction.Builder(Icon.createWithResource(context, R.drawable.ic_save), Text.SAVE, tap).build()
                putExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS, arrayOf(action))
            } else {
                // Before Android 14 the sheet has no actions of the app's own: among the apps instead.
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(LabeledIntent(save, context.packageName, Text.SAVE, R.drawable.ic_save)))
            }
        }
    }

    private fun file(id: String) = File(dir, "$id.$EXTENSION")

    companion object {
        const val FOLDER = "VAMR Calibrations"
        private const val EXTENSION = "json"
        const val MIME = "application/json"

        /** What the file picker offers to import: some apps lose the type of what they pass on. */
        val IMPORTED_MIMES = arrayOf(MIME, "text/plain", "application/octet-stream")

        /** In the cache; res/xml/shared_calibrations.xml names it too. */
        private const val SHARED = "calibrations"
    }
}
