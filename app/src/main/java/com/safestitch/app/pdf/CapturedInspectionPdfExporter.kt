package com.safestitch.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.safestitch.app.data.db.Inspection
import com.safestitch.app.util.ImageUtils
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale

/**
 * How a captured photo was connected to registered equipment. Only exact matches that can be explained to the
 * reader count; a photo is never attached to equipment because of a file name, a guess or "the last one used".
 */
enum class EquipmentLink(val label: String, val shortLabel: String) {
    SELECTED("Chosen by a person on the Inspection Details screen", "Selected"),
    SAME_PHOTO("The same photo file is evidence in an equipment inspection", "Same photo"),
    CODE_TAG("The record is tagged with the equipment's exact code", "Code tag"),
    NOT_LINKED("Not linked to registered equipment", "Not linked"),
}

/**
 * Equipment and site context of a captured photo, shown on the Inspection Details screen and printed in its PDF.
 * Every value comes from the database; when something is not recorded the text says so.
 */
data class CapturedEquipmentDetails(
    val equipmentName: String,
    val equipmentCode: String,
    val equipmentCategory: String,
    val locationPath: String,
    /** Inspector of the equipment inspection this photo belongs to ([EquipmentLink.SAME_PHOTO]); otherwise null. */
    val inspectorName: String?,
    val checkpointId: Long? = null,
    val link: EquipmentLink = EquipmentLink.NOT_LINKED,
) {
    val isLinked: Boolean get() = link != EquipmentLink.NOT_LINKED

    companion object {
        const val NOT_LINKED = "Not linked"
        const val NOT_RECORDED = "Not recorded"

        /** No equipment is known for the photo. Nothing is filled in on its behalf. */
        fun notLinked() = CapturedEquipmentDetails(
            equipmentName = EquipmentLink.NOT_LINKED.label,
            equipmentCode = NOT_LINKED,
            equipmentCategory = NOT_RECORDED,
            locationPath = NOT_RECORDED,
            inspectorName = null,
            checkpointId = null,
            link = EquipmentLink.NOT_LINKED,
        )
    }
}

/** Whether the photo file of a captured record can be used as evidence. */
enum class PhotoEvidence {
    /** The file exists and decodes as an image. */
    PRESENT,

    /** No file (or an empty one) at the recorded path. */
    MISSING,

    /** A file exists but is not a readable image. */
    UNREADABLE,
    ;

    companion object {
        fun of(file: File): PhotoEvidence {
            if (!file.isFile || file.length() <= 0L) return MISSING
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            return if (bounds.outWidth > 0 && bounds.outHeight > 0) PRESENT else UNREADABLE
        }
    }
}

/**
 * Exports a camera-captured [Inspection] record into an A4 PDF with PDFBox (`pdfbox-android`): its photo, capture
 * time, status tags and, when it is linked, the equipment it shows.
 *
 * The PDF only contains genuine evidence. When the photo file is missing or unreadable, the page says so in a
 * red warning box and embeds no picture; nothing is drawn in its place.
 */
class CapturedInspectionPdfExporter(
    private val appVersion: String = "1.0.0",
) {
    private val dateFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH)

    /**
     * Writes the PDF to [outputFile] and returns it. [exportedBy] is the signed-in person making the report; it is
     * printed as such, never as the person who took the photo (captured records do not store that).
     */
    fun write(
        inspection: Inspection,
        outputFile: File,
        context: Context? = null,
        equipmentDetails: CapturedEquipmentDetails = CapturedEquipmentDetails.notLinked(),
        exportedBy: String? = null,
    ): File {
        if (context != null && !PDFBoxResourceLoader.isReady()) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
        outputFile.parentFile?.mkdirs()

        val file = File(inspection.imagePath)
        var evidence = PhotoEvidence.of(file)
        var origWidth = 0
        var origHeight = 0
        var photo: Bitmap? = null
        if (evidence == PhotoEvidence.PRESENT) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            photo = ImageUtils.decodeSampled(file, MAX_EMBED_DIMENSION_PX)
            if (photo == null) {
                evidence = PhotoEvidence.UNREADABLE
            } else {
                origWidth = bounds.outWidth.takeIf { it > 0 } ?: photo.width
                origHeight = bounds.outHeight.takeIf { it > 0 } ?: photo.height
            }
        }

        val tags = inspection.normalizedTags.ifEmpty { listOf(Inspection.TAG_NEEDS_REVIEW) }
        val formattedDate = formatTimestamp(inspection.timestamp)
        val exportedDate = formatTimestamp(System.currentTimeMillis())
        val fileName = file.name.ifBlank { inspection.imagePath }
        val imageDescription = when (evidence) {
            PhotoEvidence.PRESENT -> String.format(
                Locale.US,
                "%s  |  %d x %d px  |  %.1f KB (%d bytes)",
                fileName, origWidth, origHeight, file.length() / 1024.0, file.length(),
            )
            PhotoEvidence.MISSING -> "$fileName  |  FILE MISSING on this device"
            PhotoEvidence.UNREADABLE -> "$fileName  |  FILE UNREADABLE (${file.length()} bytes, not an image)"
        }
        val equipmentLabel = if (equipmentDetails.isLinked) {
            "${equipmentDetails.equipmentCode} (${ellipsizeMiddle(equipmentDetails.equipmentName, 34)})"
        } else {
            "not linked"
        }

        try {
            PDDocument().use { document ->
                document.documentInformation = PDDocumentInformation().apply {
                    title = safePdfText("SafeStitch Inspection Details #C${inspection.id}")
                    author = safePdfText(exportedBy?.takeIf { it.isNotBlank() } ?: "SafeStitch")
                    subject = safePdfText(
                        "Captured Inspection #C${inspection.id} | Equipment: $equipmentLabel | Tags: ${tags.joinToString(", ")}" +
                            (if (evidence != PhotoEvidence.PRESENT) " | ${evidenceHeadline(evidence)}" else ""),
                    )
                    keywords = safePdfText(
                        (tags + listOfNotNull(
                            equipmentDetails.equipmentCode.takeIf { equipmentDetails.isLinked },
                            equipmentDetails.equipmentName.takeIf { equipmentDetails.isLinked },
                            evidenceHeadline(evidence).takeIf { evidence != PhotoEvidence.PRESENT },
                        )).filter { it.isNotBlank() }.distinct().joinToString(", "),
                    )
                    creator = safePdfText("SafeStitch v$appVersion (PDFBox-Android)")
                    creationDate = Calendar.getInstance().apply { timeInMillis = System.currentTimeMillis() }
                }

                val page = PDPage(PDRectangle.A4)
                document.addPage(page)

                val pageWidth = page.mediaBox.width // 595.27563f
                val pageHeight = page.mediaBox.height // 841.8898f
                val margin = 36f
                val contentWidth = pageWidth - margin * 2f

                val pdImage = photo?.let { JPEGFactory.createFromImage(document, it, 0.92f) }

                PDPageContentStream(document, page).use { cs ->
                    // 1. Branded header banner
                    val bannerHeight = 64f
                    val bannerBottom = pageHeight - margin - bannerHeight
                    cs.setFillRgb(11, 110, 105) // SafeStitch Brand Teal
                    cs.addRect(margin, bannerBottom, contentWidth, bannerHeight)
                    cs.fill()

                    cs.text(PDType1Font.HELVETICA_BOLD, 14.5f, margin + 14f, bannerBottom + 40f, 255, 255, 255, "SAFESTITCH  |  CAPTURED INSPECTION REPORT")
                    cs.text(PDType1Font.HELVETICA, 9f, margin + 14f, bannerBottom + 23f, 204, 232, 228, "Record #C${inspection.id}   |   Equipment: $equipmentLabel")
                    cs.text(PDType1Font.HELVETICA, 8.5f, margin + 14f, bannerBottom + 9f, 204, 232, 228, "Captured: $formattedDate   |   SafeStitch v$appVersion")

                    // 2. Status Tags Bar
                    var cursorY = bannerBottom - 22f
                    cs.text(PDType1Font.HELVETICA_BOLD, 9.5f, margin, cursorY, 11, 110, 105, "STATUS TAGS:")

                    var badgeX = margin + 84f
                    tags.forEach { tag ->
                        val label = safePdfText(tag.replace('_', ' '))
                        val textWidth = PDType1Font.HELVETICA_BOLD.getStringWidth(label) / 1000f * 8.5f
                        val badgeW = textWidth + 14f
                        val badgeH = 16f
                        val rgb = badgeColorRgb(tag)
                        cs.setFillRgb(rgb[0], rgb[1], rgb[2])
                        cs.addRect(badgeX, cursorY - 3.5f, badgeW, badgeH)
                        cs.fill()
                        cs.text(PDType1Font.HELVETICA_BOLD, 8.5f, badgeX + 7f, cursorY + 1.5f, 255, 255, 255, label)
                        badgeX += badgeW + 6f
                    }

                    if (evidence != PhotoEvidence.PRESENT) {
                        cursorY -= 18f
                        cs.text(
                            PDType1Font.HELVETICA_BOLD, 9f, margin, cursorY, 179, 38, 30,
                            "WARNING: ${evidenceHeadline(evidence)}. This report contains no photo of this record.",
                        )
                    }

                    // 3. Equipment & Site Context Section
                    cursorY -= 21f
                    cs.text(PDType1Font.HELVETICA_BOLD, 10.5f, margin, cursorY, 11, 110, 105, "EQUIPMENT & INSPECTION DETAILS")

                    cursorY -= 6f
                    val equipmentRows = listOf(
                        "Equipment Name" to equipmentDetails.equipmentName,
                        "Equipment Code (QR)" to equipmentDetails.equipmentCode,
                        "Equipment Category" to equipmentDetails.equipmentCategory,
                        "Factory Location" to ellipsizeMiddle(equipmentDetails.locationPath, 76),
                        "How it was linked" to equipmentDetails.link.label,
                        "Inspector" to (equipmentDetails.inspectorName?.takeIf { it.isNotBlank() } ?: "Not recorded for this photo"),
                        "Report exported by" to (exportedBy?.takeIf { it.isNotBlank() } ?: CapturedEquipmentDetails.NOT_RECORDED),
                    )
                    val rowHeight = 18.5f
                    drawKeyValueTable(cs, margin, contentWidth, cursorY, rowHeight, equipmentRows)
                    cursorY -= equipmentRows.size * rowHeight + 16f

                    // 4. Capture & File Metadata Section
                    cs.text(PDType1Font.HELVETICA_BOLD, 10.5f, margin, cursorY, 11, 110, 105, "CAPTURE & IMAGE FILE")

                    cursorY -= 6f
                    val captureRows = listOf(
                        "Inspection Record ID" to "C-${inspection.id} (Room table: captured_inspections)",
                        "Inspection Timestamp" to "$formattedDate (epoch ${inspection.timestamp} ms)",
                        "Status Tags" to tags.joinToString(", ") { it.replace('_', ' ') },
                        "Image File" to imageDescription,
                        "Local Storage Path" to ellipsizeMiddle(inspection.imagePath, 76),
                    )
                    drawKeyValueTable(cs, margin, contentWidth, cursorY, rowHeight, captureRows)
                    cursorY -= captureRows.size * rowHeight + 18f

                    // 5. The photo, or a warning that there is none
                    cs.text(
                        PDType1Font.HELVETICA_BOLD, 10.5f, margin, cursorY, 11, 110, 105,
                        if (pdImage != null) "CAPTURED PHOTO" else "CAPTURED PHOTO - NOT AVAILABLE",
                    )

                    val footerTop = margin + 24f
                    val imageBoxTop = cursorY - 7f
                    val imageBoxBottom = footerTop + 10f
                    val imageBoxHeight = (imageBoxTop - imageBoxBottom).coerceAtLeast(120f)

                    if (pdImage != null) {
                        cs.setFillRgb(15, 23, 22)
                        cs.addRect(margin, imageBoxBottom, contentWidth, imageBoxHeight)
                        cs.fill()

                        val pad = 10f
                        val availW = contentWidth - pad * 2f
                        val availH = imageBoxHeight - pad * 2f
                        val imgW = pdImage.width.toFloat().coerceAtLeast(1f)
                        val imgH = pdImage.height.toFloat().coerceAtLeast(1f)
                        val scale = minOf(availW / imgW, availH / imgH)
                        val drawW = imgW * scale
                        val drawH = imgH * scale
                        val drawX = margin + (contentWidth - drawW) / 2f
                        val drawY = imageBoxBottom + (imageBoxHeight - drawH) / 2f
                        cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
                    } else {
                        drawMissingEvidenceBox(cs, margin, imageBoxBottom, contentWidth, imageBoxHeight, evidence, inspection.imagePath)
                    }

                    // 6. Footer
                    cs.setStrokeRgb(214, 222, 220)
                    cs.setLineWidth(0.75f)
                    cs.moveTo(margin, footerTop)
                    cs.lineTo(pageWidth - margin, footerTop)
                    cs.stroke()

                    cs.text(
                        PDType1Font.HELVETICA, 8f, margin, margin + 7f, 90, 98, 96,
                        "SafeStitch v$appVersion  |  Equipment ${equipmentDetails.equipmentCode}  |  Generated offline with PDFBox on $exportedDate  |  Record #C${inspection.id}  |  Page 1 of 1",
                    )
                }

                document.save(outputFile)
            }
        } finally {
            photo?.recycle()
        }

        return outputFile
    }

    private fun drawMissingEvidenceBox(
        cs: PDPageContentStream,
        left: Float,
        bottom: Float,
        width: Float,
        height: Float,
        evidence: PhotoEvidence,
        path: String,
    ) {
        cs.setFillRgb(253, 236, 234)
        cs.addRect(left, bottom, width, height)
        cs.fill()
        cs.setStrokeRgb(179, 38, 30)
        cs.setLineWidth(2f)
        cs.addRect(left, bottom, width, height)
        cs.stroke()

        val explanation = when (evidence) {
            PhotoEvidence.UNREADABLE -> "A file exists at the recorded path, but it is not a readable image."
            else -> "The photo file for this record was not found on this device when this report was made."
        }
        val lines = listOf(
            explanation,
            "No picture is shown here and no picture was put in its place.",
            "Capture the photo again if this record is needed as evidence.",
            "Recorded path: ${ellipsizeMiddle(path, 80)}",
        )
        var y = bottom + height / 2f + 34f
        cs.text(PDType1Font.HELVETICA_BOLD, 15f, left + 18f, y, 179, 38, 30, evidenceHeadline(evidence))
        y -= 24f
        lines.forEach { line ->
            cs.text(PDType1Font.HELVETICA, 9.5f, left + 18f, y, 60, 20, 18, line)
            y -= 15f
        }
    }

    private fun evidenceHeadline(evidence: PhotoEvidence): String = when (evidence) {
        PhotoEvidence.PRESENT -> "PHOTO EVIDENCE PRESENT"
        PhotoEvidence.MISSING -> "PHOTO EVIDENCE MISSING"
        PhotoEvidence.UNREADABLE -> "PHOTO EVIDENCE UNREADABLE"
    }

    private fun drawKeyValueTable(
        cs: PDPageContentStream,
        margin: Float,
        contentWidth: Float,
        startTopY: Float,
        rowHeight: Float,
        rows: List<Pair<String, String>>,
    ) {
        rows.forEachIndexed { idx, (label, value) ->
            val rowBottom = startTopY - (idx + 1) * rowHeight
            if (idx % 2 == 0) {
                cs.setFillRgb(242, 247, 246)
            } else {
                cs.setFillRgb(255, 255, 255)
            }
            cs.addRect(margin, rowBottom, contentWidth, rowHeight)
            cs.fill()

            cs.setStrokeRgb(214, 222, 220)
            cs.setLineWidth(0.5f)
            cs.addRect(margin, rowBottom, contentWidth, rowHeight)
            cs.stroke()

            cs.text(PDType1Font.HELVETICA_BOLD, 8.5f, margin + 10f, rowBottom + 5.5f, 74, 99, 96, label)
            cs.text(PDType1Font.HELVETICA, 8.5f, margin + 145f, rowBottom + 5.5f, 23, 29, 28, value)
        }
    }

    private fun PDPageContentStream.text(
        font: PDType1Font,
        size: Float,
        x: Float,
        y: Float,
        r: Int,
        g: Int,
        b: Int,
        value: String,
    ) {
        beginText()
        setFillRgb(r, g, b)
        setFont(font, size)
        newLineAtOffset(x, y)
        showText(safePdfText(value))
        endText()
    }

    private fun PDPageContentStream.setFillRgb(r: Int, g: Int, b: Int) {
        setNonStrokingColor(r / 255f, g / 255f, b / 255f)
    }

    private fun PDPageContentStream.setStrokeRgb(r: Int, g: Int, b: Int) {
        setStrokingColor(r / 255f, g / 255f, b / 255f)
    }

    private fun formatTimestamp(millis: Long): String =
        dateFormatter.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private fun badgeColorRgb(tag: String): IntArray = when (tag.trim().uppercase(Locale.ROOT)) {
        Inspection.TAG_PASS -> intArrayOf(27, 127, 59)
        Inspection.TAG_FAIL -> intArrayOf(179, 38, 30)
        Inspection.TAG_NEEDS_REVIEW, Inspection.TAG_FOLLOW_UP -> intArrayOf(138, 81, 0)
        else -> intArrayOf(11, 110, 105)
    }

    private fun ellipsizeMiddle(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val keep = (maxChars - 3) / 2
        return text.take(keep) + "..." + text.takeLast(keep)
    }

    private fun safePdfText(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when {
                ch == '›' || ch == '»' -> append('>')
                ch == '·' || ch == '•' -> append('|')
                ch == '×' -> append('x')
                ch == '–' || ch == '—' -> append('-')
                ch.code in 32..126 -> append(ch)
                ch.code in 160..255 -> append(ch)
                else -> append(' ')
            }
        }
    }

    private companion object {
        const val MAX_EMBED_DIMENSION_PX = 2048
    }
}
