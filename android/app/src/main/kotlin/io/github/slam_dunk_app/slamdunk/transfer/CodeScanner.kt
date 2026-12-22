package io.github.slam_dunk_app.slamdunk.transfer

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import zxingcpp.BarcodeReader
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Looks for a laptop's pairing code in the camera's frames, a few times a second, on its own
 * thread (behaviour.md, "Laptops"). Ignores every other code.
 */
class CodeScanner(private val onCode: (Pairings.Code) -> Unit) {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "code-scanner") }
    private val busy = AtomicBoolean(false)
    private var lastMs = 0L
    private var bitmap: Bitmap? = null
    private val reader by lazy {
        BarcodeReader(
            BarcodeReader.Options().apply {
                formats = setOf(BarcodeReader.Format.QR_CODE)
                tryRotate = true
                tryInvert = false
            },
        )
    }

    /** A grayscale frame (one byte per pixel, rows [width] long). Copied; may be reused after. */
    fun offer(y: ByteArray, width: Int, height: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastMs < INTERVAL_MS || !busy.compareAndSet(false, true)) return
        lastMs = now
        val image = bitmapFor(width, height)
        if (image.rowBytes == width) {
            image.copyPixelsFromBuffer(ByteBuffer.wrap(y, 0, width * height))
        } else {
            val rows = ByteBuffer.allocate(image.rowBytes * height)
            for (r in 0 until height) rows.put(y, r * width, width).position((r + 1) * image.rowBytes)
            rows.rewind()
            image.copyPixelsFromBuffer(rows)
        }
        thread.execute {
            try {
                val results = reader.read(image, Rect(0, 0, width, height), 0)
                results.firstNotNullOfOrNull { it.text?.let(Pairings::parse) }?.let(onCode)
            } catch (e: Exception) {
                Log.w(TAG, "scan failed: $e")
            } finally {
                busy.set(false)
            }
        }
    }

    private fun bitmapFor(width: Int, height: Int): Bitmap {
        val b = bitmap
        if (b != null && b.width == width && b.height == height) return b
        return Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).also { bitmap = it }
    }

    private companion object {
        const val TAG = "CodeScanner"
        const val INTERVAL_MS = 250L
    }
}
