package io.github.slam_dunk_app.slamdunk.calibration

import io.github.slam_dunk_app.calibration.SavedCalibration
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

    private fun file(id: String) = File(dir, "$id.$EXTENSION")

    companion object {
        const val FOLDER = "VAMR Calibrations"
        private const val EXTENSION = "json"
    }
}
