package com.safestitch.app.qr

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX analyzer that decodes QR codes and barcodes from the luminance (Y) plane of each frame.
 * Reports the first code found, then pauses until [resume] is called.
 *
 * QR / Data Matrix / Aztec / PDF417 codes are reported on the first read (they carry error correction).
 * A 1D barcode must be read twice with the same text first: a single 1D read from a moving camera can be a
 * misread of stripes, text or fabric, which used to open "New equipment" for a code that does not exist.
 */
class QrCodeAnalyzer(private val onQrCode: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val paused = AtomicBoolean(false)
    private var buffer = ByteArray(0)

    @Volatile
    private var pendingBarcode: String? = null

    override fun analyze(image: ImageProxy) {
        try {
            if (paused.get()) return
            val plane = image.planes.firstOrNull() ?: return
            val rowStride = plane.rowStride
            val needed = rowStride * image.height
            if (buffer.size < needed) buffer = ByteArray(needed)
            val source = plane.buffer
            source.rewind()
            source.get(buffer, 0, minOf(source.remaining(), needed))
            val decoded = QrCodec.readLuminance(buffer, rowStride, image.width, image.height) ?: return
            if (!accept(decoded)) return
            if (paused.compareAndSet(false, true)) onQrCode(decoded.text)
        } finally {
            image.close()
        }
    }

    /** True when [decoded] should be reported now (see the class comment). */
    internal fun accept(decoded: QrCodec.Decoded): Boolean {
        if (decoded.isTwoDimensional) {
            pendingBarcode = null
            return true
        }
        if (pendingBarcode == decoded.text) {
            pendingBarcode = null
            return true
        }
        pendingBarcode = decoded.text
        return false
    }

    fun resume() {
        pendingBarcode = null
        paused.set(false)
    }
}
