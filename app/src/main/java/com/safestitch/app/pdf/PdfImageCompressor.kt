package com.safestitch.app.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File

/**
 * Keeps reports light: Android's PdfDocument stores every picture losslessly, so a report with a few photos can
 * be several MB. This re-encodes the photos inside a finished PDF as JPEG (typically 5–10× smaller).
 * Small images and images with transparency (the logo, icons) are left exactly as they are.
 * Needs PDFBoxResourceLoader.init(context) first (ReportService does it).
 */
object PdfImageCompressor {
    private const val MIN_SIDE = 200

    /** Rewrites [file] in place when that makes it smaller. Returns true if it did; on any problem the PDF is unchanged. */
    fun compress(file: File, quality: Float = 0.78f): Boolean {
        val temp = File(file.parentFile, file.name + ".jpeg.tmp")
        return try {
            val changed = PDDocument.load(file).use { doc ->
                val seen = HashSet<Any>()
                var count = 0
                doc.pages.forEach { page -> page.resources?.let { count += recompress(doc, it, quality, seen) } }
                if (count > 0) doc.save(temp)
                count > 0
            }
            changed && temp.length() in 1 until file.length() && temp.renameTo(file)
        } catch (_: Exception) {
            false
        } finally {
            temp.delete()
        }
    }

    private fun recompress(doc: PDDocument, resources: PDResources, quality: Float, seen: MutableSet<Any>): Int {
        var count = 0
        for (name in resources.xObjectNames.toList()) {
            when (val x = resources.getXObject(name)) {
                is PDImageXObject -> {
                    if (!seen.add(x.cosObject)) continue
                    if (x.width < MIN_SIDE || x.height < MIN_SIDE || x.suffix == "jpg" || x.softMask != null) continue
                    val bitmap = x.image ?: continue
                    resources.put(name, JPEGFactory.createFromImage(doc, bitmap, quality))
                    bitmap.recycle()
                    count++
                }
                is PDFormXObject -> if (seen.add(x.cosObject)) x.resources?.let { count += recompress(doc, it, quality, seen) }
            }
        }
        return count
    }
}
