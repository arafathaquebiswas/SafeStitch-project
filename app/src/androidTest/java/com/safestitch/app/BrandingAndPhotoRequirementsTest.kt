package com.safestitch.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.safestitch.app.data.CatalogRepository
import com.safestitch.app.data.InspectionRepository
import com.safestitch.app.data.PhotoStorage
import com.safestitch.app.data.ReportBranding
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.domain.ChecklistTemplates
import com.safestitch.app.data.db.DatabaseSeed
import com.safestitch.app.domain.CheckpointType
import com.safestitch.app.domain.ChecklistQuestion
import com.safestitch.app.domain.ItemResult
import com.safestitch.app.pdf.PdfImageCompressor
import com.safestitch.app.pdf.ReportPdfWriter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.safestitch.app.util.ImageUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Brief requirements: required photos, JSON-editable inspection points, compressed photos, branded PDF.
 * Throwaway in-memory database and cache files only; the app's real data is never touched.
 */
@RunWith(AndroidJUnit4::class)
class BrandingAndPhotoRequirementsTest {
    private lateinit var context: Context
    private lateinit var db: SafeStitchDatabase
    private lateinit var photos: PhotoStorage
    private lateinit var repo: InspectionRepository
    private lateinit var catalog: CatalogRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = SafeStitchDatabase.inMemory(context)
        photos = PhotoStorage(context)
        repo = InspectionRepository(db, photos)
        catalog = CatalogRepository(db)
    }

    @After
    fun tearDown() = db.close()

    /** A camera-sized, detailed photo (noise compresses badly, like real pictures). */
    private fun cameraPhoto(width: Int = 4000, height: Int = 3000): File {
        val file = photos.newPhotoFile()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val random = Random(7)
        val pixels = IntArray(width) { Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
        for (y in 0 until height) bitmap.setPixels(pixels.also { it.shuffle(random) }, 0, width, 0, y, width, 1)
        Canvas(bitmap).drawCircle(width / 2f, height / 2f, height / 4f, Paint().apply { color = Color.rgb(179, 38, 30) })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        return file
    }

    @Test
    fun importedQuestionsReplaceTheChecklistAndCarryPhotoRequired() = runBlocking {
        val before = catalog.exportQuestions().count { it.type == "FIRE_ALARM" && it.active }
        assertTrue(before > 0)
        val loaded = catalog.importQuestions(
            listOf(
                ChecklistQuestion("FIRE_ALARM", "Panel", "No fault lights on the panel", critical = true, photoRequired = true),
                ChecklistQuestion("FIRE_ALARM", "Call points", "Glass intact", photoRequired = false),
            ),
        )
        assertEquals(2, loaded)
        val active = catalog.exportQuestions().filter { it.type == "FIRE_ALARM" && it.active }
        assertEquals(listOf("No fault lights on the panel", "Glass intact"), active.map { it.question })
        // Old questions are switched off, not deleted; other types are untouched.
        assertEquals(before + 2, catalog.exportQuestions().count { it.type == "FIRE_ALARM" })

        val cp = repo.createCheckpoint("FA-9", "Alarm panel 9", "", CheckpointType.FIRE_ALARM)
        val items = repo.getInspection(repo.startOrResumeInspection(cp, "Rina", null))!!.sortedItems
        assertEquals(listOf(true, false), items.map { it.photoRequired })
    }

    @Test
    fun newEquipmentTypesGetTheirChecklistOnPhonesThatAlreadyHaveData() = runBlocking {
        val sql = db.openHelper.writableDatabase
        // A phone set up before emergency light / fire water existed, where an admin switched off boiler questions.
        sql.execSQL("DELETE FROM template_questions WHERE type IN ('EMERGENCY_LIGHT', 'FIRE_WATER')")
        sql.execSQL("UPDATE template_questions SET active = 0 WHERE type = 'BOILER'")
        DatabaseSeed.seedMissingTypes(sql)

        val all = catalog.exportQuestions()
        assertEquals(ChecklistTemplates.forType(CheckpointType.EMERGENCY_LIGHT).size, all.count { it.type == "EMERGENCY_LIGHT" })
        assertEquals(ChecklistTemplates.forType(CheckpointType.FIRE_WATER).size, all.count { it.type == "FIRE_WATER" })
        assertTrue("the admin's switched-off questions stay off", all.filter { it.type == "BOILER" }.none { it.active })
        DatabaseSeed.seedMissingTypes(sql)
        assertEquals("seeding again adds nothing", all.size, catalog.exportQuestions().size)

        val hoseReel = repo.createCheckpoint("FW-1", "Hose reel 1", "Ground floor", CheckpointType.FIRE_WATER)
        val items = repo.getInspection(repo.startOrResumeInspection(hoseReel, "Kamal", null))!!.sortedItems
        assertEquals(ChecklistTemplates.forType(CheckpointType.FIRE_WATER).map { it.question }, items.map { it.question })
    }

    @Test
    fun cameraPhotoIsShrunkForStorage() {
        val file = cameraPhoto()
        val original = file.length()
        assertTrue(ImageUtils.compressForStorage(file))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.absolutePath, it) }
        assertEquals(ImageUtils.STORED_MAX_DIMENSION, maxOf(bounds.outWidth, bounds.outHeight))
        assertTrue("expected a much smaller file: $original -> ${file.length()}", file.length() < original / 3)
        // A second pass does not grow or damage the photo.
        assertFalse(ImageUtils.compressForStorage(file) && file.length() > original)
    }

    @Test
    fun brandedReportShowsLogoAndStaysLightWithPhotos() = runBlocking {
        val logo = File(context.cacheDir, "test-logo.png")
        val logoBitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        Canvas(logoBitmap).apply { drawColor(Color.rgb(255, 196, 0)); drawCircle(150f, 150f, 110f, Paint().apply { color = Color.rgb(0, 70, 160) }) }
        logo.outputStream().use { logoBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        logoBitmap.recycle()

        val cp = repo.createCheckpoint("FE-20", "Extinguisher 20", "Stair A", CheckpointType.FIRE_EXTINGUISHER)
        val id = repo.startOrResumeInspection(cp, "Rina Akter", null)
        val items = repo.getInspection(id)!!.sortedItems
        items.forEach { repo.setItemResult(it, ItemResult.PASS) }
        repeat(4) { index ->
            val photo = cameraPhoto()
            ImageUtils.compressForStorage(photo)
            repo.addPhoto(id, items[index % items.size].id, photo.name)
        }
        repo.submitInspection(id, System.currentTimeMillis(), "unused.pdf")

        val out = File(context.cacheDir, "branded-report-test.pdf")
        val branding = ReportBranding(companyName = "Dhaka Garments Ltd", footerText = "Plot 12, Savar EPZ · +880 1700 000000", logoFile = logo)
        val pages = ReportPdfWriter(photos, "test", branding = branding).write(repo.getInspection(id)!!, out)
        assertTrue(pages >= 1)
        // As ReportService does: re-encode the (lossless) photos as JPEG. Noise photos are the worst case.
        PDFBoxResourceLoader.init(context)
        val lossless = out.length()
        assertTrue(PdfImageCompressor.compress(out))
        assertTrue("PDF with 4 photos should stay light: $lossless -> ${out.length()} bytes", out.length() < lossless / 2 && out.length() < 2_500_000)
        assertEquals(pages, ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfRenderer(it).use { r -> r.pageCount } })

        // The logo tile is drawn at the left of the title bar: its yellow must be there.
        val page = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                renderer.openPage(0).use { p ->
                    Bitmap.createBitmap(p.width * 2, p.height * 2, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(Color.WHITE)
                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
        val yellow = (0 until page.width / 3).sumOf { x ->
            (0 until page.height / 8).count { y -> page.getPixel(x, y).let { Color.red(it) > 230 && Color.green(it) in 170..220 && Color.blue(it) < 60 } }
        }
        // Kept for a visual check: adb exec-out run-as <package> cat cache/branded-report-page1.png
        File(context.cacheDir, "branded-report-page1.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        page.recycle()
        assertTrue("logo not found in the title bar", yellow > 200)
    }
}
