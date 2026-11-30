package com.safestitch.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrPayloadTest {
    @Test
    fun parsesSafeStitchLabelPayload() {
        assertEquals("SS-LINE-04", QrPayload.parseCheckpointCode("SAFESTITCH:CP:SS-LINE-04"))
    }

    @Test
    fun prefixIsCaseInsensitiveAndCodeIsNormalised() {
        assertEquals("SS-LINE-04", QrPayload.parseCheckpointCode("  safestitch:cp: ss-line-04 \n"))
    }

    @Test
    fun acceptsPlainAssetTags() {
        assertEquals("FE-0012", QrPayload.parseCheckpointCode("fe-0012"))
    }

    @Test
    fun rejectsBlankTooLongAndControlCharacters() {
        assertNull(QrPayload.parseCheckpointCode("   "))
        assertNull(QrPayload.parseCheckpointCode("SAFESTITCH:CP:"))
        assertNull(QrPayload.parseCheckpointCode("A".repeat(QrPayload.MAX_CODE_LENGTH + 1)))
        assertNull(QrPayload.parseCheckpointCode("AB\u0000CD"))
    }

    @Test
    fun rejectsLinksAndOtherQrDataFormats() {
        listOf(
            "https://example.com/product/123",
            "http://shop.example/FE-12",
            "WIFI:S:Factory;T:WPA;P:secret;;",
            "mailto:safety@example.com",
            "tel:+8801000000000",
            "BEGIN:VCARD",
        ).forEach { raw ->
            assertTrue(raw, QrPayload.isForeignPayload(raw))
            assertNull(raw, QrPayload.parseCheckpointCode(raw))
        }
        assertFalse(QrPayload.isForeignPayload("SAFESTITCH:CP:FE-101"))
        assertFalse(QrPayload.isForeignPayload("FE-0012"))
    }

    @Test
    fun saysWhatKindOfCodeWasScannedInstead() {
        assertTrue(QrPayload.notALabelMessage("WIFI:T:WPA;P:secret;S:Factory;H:false;").startsWith("This QR code is a Wi-Fi network login"))
        assertTrue(QrPayload.notALabelMessage("https://example.com").startsWith("This QR code is a web link"))
        assertTrue(QrPayload.notALabelMessage("BEGIN:VCARD").startsWith("This QR code is a contact card"))
        // The message never repeats the code's content (a Wi-Fi code holds the password).
        assertFalse(QrPayload.notALabelMessage("WIFI:T:WPA;P:secret;S:Factory;H:false;").contains("secret"))
    }

    @Test
    fun labelPayloadRoundTrips() {
        val code = "SS-FIRE-12"
        assertEquals(code, QrPayload.parseCheckpointCode(QrPayload.forCheckpoint(code)))
    }
}
