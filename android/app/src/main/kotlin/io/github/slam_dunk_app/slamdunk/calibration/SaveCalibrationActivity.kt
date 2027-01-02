package io.github.slam_dunk_app.slamdunk.calibration

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.slam_dunk_app.core.Text
import kotlin.concurrent.thread

/**
 * Save in the share sheet of a calibration: the system's dialog for where to put the file, which is
 * all there is to see of it. The share sheet itself lists only apps that take the file, and the
 * system's file manager is none.
 */
class SaveCalibrationActivity : ComponentActivity() {
    private val place = registerForActivityResult(ActivityResultContracts.CreateDocument(CalibrationFiles.MIME)) { target ->
        val source = intent.data
        if (target == null || source == null) finish() else save(source, target)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Otherwise the dialog is open already, and its answer comes to this new one.
        if (savedInstanceState == null) place.launch(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty())
    }

    private fun save(source: Uri, target: Uri) {
        val app = applicationContext
        // The place can be in a cloud, and slow.
        thread(name = "save calibration") {
            val saved = runCatching {
                app.contentResolver.openInputStream(source)!!.use { from ->
                    app.contentResolver.openOutputStream(target, "wt")!!.use { from.copyTo(it) }
                }
            }.onFailure { Log.e("SaveCalibration", "can't save the calibration", it) }.isSuccess
            runOnUiThread {
                if (!saved) Toast.makeText(app, Text.NOT_SAVED, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    companion object {
        /** Saves the calibration file at [uri], one of this app's own, as [name] unless another is given. */
        fun intent(context: Context, uri: Uri, name: String): Intent =
            Intent(context, SaveCalibrationActivity::class.java).setData(uri).putExtra(Intent.EXTRA_TITLE, name)
    }
}
