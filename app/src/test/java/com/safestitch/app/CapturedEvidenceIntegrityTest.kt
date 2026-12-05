package com.safestitch.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.safestitch.app.data.InspectionRepository
import com.safestitch.app.data.PhotoStorage
import com.safestitch.app.data.db.Inspection
import com.safestitch.app.data.db.SafeStitchDatabase
import com.safestitch.app.domain.CheckpointType
import com.safestitch.app.domain.ChecklistTemplates
import com.safestitch.app.pdf.CapturedEquipmentDetails
import com.safestitch.app.pdf.EquipmentLink
import com.safestitch.app.pdf.PhotoEvidence
import com.safestitch.app.pdf.ReportService
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Regression tests for false inspection evidence in captured photos: a photo is never attached to equipment it was
 * not linked to, a missing photo is reported as missing (never replaced by a drawn picture), and a fresh install
 * holds no invented records.
 */
// Real image decoding (Robolectric's default "legacy" graphics reports any file as a 100 x 100 picture).
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class CapturedEvidenceIntegrityTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: SafeStitchDatabase
    private lateinit var photos: PhotoStorage
    private lateinit var repo: InspectionRepository
    private lateinit var reports: ReportService
    private val made = mutableListOf<File>()

    @Before
    fun setUp() {
        context.deleteDatabase(SafeStitchDatabase.FILE_NAME)
        db = SafeStitchDatabase.create(context)
        photos = PhotoStorage(context)
        repo = InspectionRepository(db, photos, clock = { 1_765_000_000_000L })
        reports = ReportService(context, repo, photos)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(SafeStitchDatabase.FILE_NAME)
        made.forEach { it.delete() }
    }

    // --- fresh install --------------------------------------------------------------------------

    @Test
    fun freshInstallHasTheChecklistsButNoInventedRecords() = runBlocking {
        val sql = db.openHelper.readableDatabase
        fun count(table: String) = sql.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }
        assertEquals(0L, count("captured_inspections"))
        assertEquals(0L, count("checkpoints"))
        assertEquals(0L, count("inspections"))
        assertEquals(0L, count("photos"))
        assertEquals(0L, count("corrective_actions"))
        assertEquals(0L, count("hazard_reports"))
        val expectedQuestions = CheckpointType.entries.sumOf { ChecklistTemplates.forType(it).size }.toLong()
        assertEquals(expectedQuestions, count("template_questions"))
    }

    // --- equipment linking ----------------------------------------------------------------------

    @Test
    fun photoWithoutAnExactMatchIsNeverAttachedToOtherEquipment() = runBlocking {
        val fe = repo.createCheckpoint("FE-101", "CO2 extinguisher, main hall", "Bay 2", CheckpointType.FIRE_EXTINGUISHER)
        val el = repo.createCheckpoint("EL-204", "Main distribution panel", "Room 4", CheckpointType.ELECTRICAL)
        // A recent inspection exists: the old code linked unmatched photos to "the latest inspected equipment".
        repo.startOrResumeInspection(el, "Rina Akter", null)

        val misleadingPaths = listOf(
            "/data/photos/IMG_fire_corridor.jpg", // the old code matched the word "fire"
            "/data/photos/IMG_FE12_gauge.jpg", // the old code matched "fe12"
            "/data/photos/IMG_electrical_room.jpg", // the old code matched "electrical"
            "/data/photos/IMG_FE-101_maybe.jpg", // an equipment code inside a file name is not a link
            "/data/photos/IMG_123.jpg", // nothing at all
        )
        misleadingPaths.forEach { path ->
            val captured = repo.getCapturedInspection(repo.recordCapturedInspection(path, listOf(Inspection.TAG_FAIL)))!!
            val details = repo.resolveCapturedEquipmentDetails(captured)
            assertEquals(path, EquipmentLink.NOT_LINKED, details.link)
            assertNull(path, details.checkpointId)
            assertFalse(path, details.checkpointId == fe || details.checkpointId == el)
            assertNull("No inspector is invented for $path", details.inspectorName)
            assertEquals(CapturedEquipmentDetails.notLinked(), details)
        }
    }

    @Test
    fun onlyExactLinksAreMadeAndEachSaysHowItWasMade() = runBlocking {
        val fe = repo.createCheckpoint("FE-101", "CO2 extinguisher, main hall", "Bay 2", CheckpointType.FIRE_EXTINGUISHER)
        val el = repo.createCheckpoint("EL-204", "Main distribution panel", "Room 4", CheckpointType.ELECTRICAL)

        // Tag equal to the equipment code.
        val tagged = repo.getCapturedInspection(repo.recordCapturedInspection("/x/a.jpg", listOf("PASS", "FE-101")))!!
        repo.resolveCapturedEquipmentDetails(tagged).let {
            assertEquals(EquipmentLink.CODE_TAG, it.link)
            assertEquals(fe, it.checkpointId)
            assertEquals("FE-101", it.equipmentCode)
            assertNull(it.inspectorName)
        }

        // Tags naming two different pieces of equipment are ambiguous: not linked.
        val ambiguous = repo.getCapturedInspection(repo.recordCapturedInspection("/x/b.jpg", listOf("FE-101", "EL-204")))!!
        assertEquals(EquipmentLink.NOT_LINKED, repo.resolveCapturedEquipmentDetails(ambiguous).link)

        // Chosen by a person wins over a tag.
        repo.resolveCapturedEquipmentDetails(tagged, overrideCheckpointId = el).let {
            assertEquals(EquipmentLink.SELECTED, it.link)
            assertEquals(el, it.checkpointId)
            assertNull("Choosing equipment does not make anyone the inspector", it.inspectorName)
        }

        // The very same photo file is evidence in an inspection: that inspection's own equipment and inspector.
        val inspectionId = repo.startOrResumeInspection(el, "Rina Akter", null)
        val photoFile = photos.newPhotoFile().also { writeJpeg(it, 320, 200); made += it }
        repo.addPhoto(inspectionId, null, photoFile.name)
        val samePhoto = repo.getCapturedInspection(repo.recordCapturedInspection(photoFile.absolutePath, listOf("PASS")))!!
        repo.resolveCapturedEquipmentDetails(samePhoto).let {
            assertEquals(EquipmentLink.SAME_PHOTO, it.link)
            assertEquals(el, it.checkpointId)
            assertEquals("EL-204", it.equipmentCode)
            assertEquals("Rina Akter", it.inspectorName)
        }

        // A different file with the same name in another folder is not the same photo.
        val lookalike = repo.getCapturedInspection(repo.recordCapturedInspection("/sdcard/Other/${photoFile.name}", listOf("PASS")))!!
        assertEquals(EquipmentLink.NOT_LINKED, repo.resolveCapturedEquipmentDetails(lookalike).link)
    }

    // --- PDF evidence ---------------------------------------------------------------------------

    @Test
    fun missingPhotoPdfSaysTheEvidenceIsMissingAndEmbedsNoPicture() = runBlocking {
        val missingPath = File(context.filesDir, "photos/IMG_FE101_gauge_check.jpg").absolutePath
        val captured = repo.getCapturedInspection(repo.recordCapturedInspection(missingPath, listOf(Inspection.TAG_PASS)))!!
        assertEquals(PhotoEvidence.MISSING, PhotoEvidence.of(File(missingPath)))

        val pdf = reports.exportCapturedInspectionPdf(captured, exportedBy = "Test Admin").also { made += it; keep(it, "1-missing-photo") }
        PDDocument.load(pdf).use { doc ->
            val text = PDFTextStripper().getText(doc)
            assertEquals("No picture may be embedded for a missing photo", 0, imageCount(doc))
            assertTrue(text.contains("PHOTO EVIDENCE MISSING"))
            assertTrue(text.contains("FILE MISSING"))
            assertTrue(text.contains("no picture was put in its place"))
            assertTrue(text.contains("Not linked to registered equipment"))
            assertTrue(doc.documentInformation.subject.contains("PHOTO EVIDENCE MISSING"))
            assertNoInventedText(text)
        }
    }

    @Test
    fun unreadablePhotoFileIsReportedAsUnreadable() = runBlocking {
        val broken = photos.newPhotoFile().also { it.writeText("this is not an image"); made += it }
        val captured = repo.getCapturedInspection(repo.recordCapturedInspection(broken.absolutePath))!!
        assertEquals(PhotoEvidence.UNREADABLE, PhotoEvidence.of(broken))

        val pdf = reports.exportCapturedInspectionPdf(captured).also { made += it; keep(it, "2-unreadable-photo") }
        PDDocument.load(pdf).use { doc ->
            val text = PDFTextStripper().getText(doc)
            assertEquals(0, imageCount(doc))
            assertTrue(text.contains("PHOTO EVIDENCE UNREADABLE"))
            assertNoInventedText(text)
        }
    }

    @Test
    fun realPhotoIsEmbeddedOnceAtItsOwnSizeWithTheLinkedEquipment() = runBlocking {
        val fe = repo.createCheckpoint("FE-101", "CO2 extinguisher, main hall", "Bay 2", CheckpointType.FIRE_EXTINGUISHER)
        val photo = photos.newPhotoFile().also { writeJpeg(it, 640, 400); made += it }
        val captured = repo.getCapturedInspection(repo.recordCapturedInspection(photo.absolutePath, listOf(Inspection.TAG_FAIL)))!!
        assertEquals(PhotoEvidence.PRESENT, PhotoEvidence.of(photo))

        val details = repo.resolveCapturedEquipmentDetails(captured, overrideCheckpointId = fe)
        val pdf = reports.exportCapturedInspectionPdf(captured, details, exportedBy = "Test Admin").also { made += it; keep(it, "3-real-photo") }
        PDDocument.load(pdf).use { doc ->
            val text = PDFTextStripper().getText(doc)
            val images = images(doc)
            assertEquals("Exactly the one real photo is embedded", 1, images.size)
            assertEquals(640, images.single().width)
            assertEquals(400, images.single().height)
            assertTrue(text.contains("640 x 400 px"))
            assertTrue(text.contains("FE-101"))
            assertTrue(text.contains("Chosen by a person"))
            assertTrue(text.contains("Report exported by"))
            assertFalse(text.contains("MISSING"))
            assertFalse(text.contains("UNREADABLE"))
            assertNoInventedText(text)
        }
    }

    // --- helpers --------------------------------------------------------------------------------

    /** Text the old code invented for photos it could not match. None of it may ever appear again. */
    private fun assertNoInventedText(text: String) {
        listOf(
            "CO2 Extinguisher — Lobby North", "Lobby North", "FE-12", "EP-04", "MG-09", "Sewing Line 4 Needle Guard",
            "Main Distribution Panel EP-04", "Factory Floor Safety Checkpoint", "SS-CAP-", "Main Factory",
            "Offline Capture Station", "Field Safety Inspector", "Seeded sample", "1920 x 1080",
        ).forEach { invented -> assertFalse("PDF must not contain invented text \"$invented\"", text.contains(invented)) }
    }

    /** Keeps a copy of a generated PDF in app/build/evidence-pdfs/ so a person can look at it. */
    private fun keep(pdf: File, name: String) {
        val dir = File("build/evidence-pdfs").apply { mkdirs() }
        pdf.copyTo(File(dir, "$name.pdf"), overwrite = true)
    }

    private fun images(doc: PDDocument): List<PDImageXObject> {
        val resources = doc.getPage(0).resources
        return resources.xObjectNames.mapNotNull { resources.getXObject(it) as? PDImageXObject }
    }

    private fun imageCount(doc: PDDocument) = images(doc).size

    private fun writeJpeg(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(20, 120, 90))
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
    }
}
