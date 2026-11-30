package com.safestitch.app.qr

import com.google.zxing.BarcodeFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the live-camera analyzer reports a code (QR at once; 1D barcodes only after a second identical read). */
class QrCodeAnalyzerTest {
    private val reported = mutableListOf<String>()
    private val analyzer = QrCodeAnalyzer { reported += it }

    @Test
    fun qrCodeIsAcceptedOnTheFirstRead() {
        assertTrue(analyzer.accept(QrCodec.Decoded("SAFESTITCH:CP:FE-101", BarcodeFormat.QR_CODE)))
        assertTrue(analyzer.accept(QrCodec.Decoded("FE-102", BarcodeFormat.DATA_MATRIX)))
    }

    @Test
    fun barcodeNeedsTheSameTextTwice() {
        val read = QrCodec.Decoded("FE-0012", BarcodeFormat.CODE_128)
        assertFalse(analyzer.accept(read))
        assertTrue(analyzer.accept(read))
    }

    @Test
    fun aDifferentMisreadDoesNotConfirmABarcode() {
        assertFalse(analyzer.accept(QrCodec.Decoded("0000", BarcodeFormat.ITF)))
        assertFalse(analyzer.accept(QrCodec.Decoded("FE-0012", BarcodeFormat.CODE_128)))
        assertTrue(analyzer.accept(QrCodec.Decoded("FE-0012", BarcodeFormat.CODE_128)))
    }

    @Test
    fun resumeForgetsAHalfConfirmedBarcode() {
        val read = QrCodec.Decoded("FE-0012", BarcodeFormat.CODE_128)
        assertFalse(analyzer.accept(read))
        analyzer.resume()
        assertFalse(analyzer.accept(read))
    }

    @Test
    fun luminanceReadReportsTheFormat() {
        val matrix = QrCodec.encodeModules("SAFESTITCH:CP:FE-101")
        val scale = 6
        val pad = 40
        val width = matrix.width * scale + 2 * pad
        val height = matrix.height * scale + 2 * pad
        val rowStride = width + 64 // camera buffers are often padded
        val data = ByteArray(rowStride * height) { 0xFF.toByte() }
        for (y in 0 until matrix.height * scale) for (x in 0 until matrix.width * scale) {
            if (matrix.get(x / scale, y / scale)) data[(y + pad) * rowStride + x + pad] = 0
        }
        val decoded = QrCodec.readLuminance(data, rowStride, width, height)
        assertEquals("SAFESTITCH:CP:FE-101", decoded?.text)
        assertEquals(BarcodeFormat.QR_CODE, decoded?.format)
        assertTrue(decoded!!.isTwoDimensional)
    }
}
