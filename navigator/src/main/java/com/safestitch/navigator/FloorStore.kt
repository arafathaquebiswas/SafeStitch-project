package com.safestitch.navigator

import android.app.Application
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import androidx.core.graphics.createBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

@Serializable
data class Atlas(val selected: String, val floors: List<FloorPlan>) {
    val active: FloorPlan get() = floors.first { it.id == selected }
    val buildings: List<String> get() = floors.map { it.buildingLabel }.distinct().sortedBy { it.lowercase() }
    fun floorsIn(building: String): List<FloorPlan> = floors.filter { it.buildingLabel == building }
}

private val sample = FloorPlan(
    id = "sample",
    name = "Example campus · Ground floor",
    width = 1000, height = 640,
    places = listOf(
        Place(1, "Entrance", PlanPoint(110.0, 316.0)),
        Place(2, "West junction", PlanPoint(245.0, 316.0)),
        Place(3, "Design studio", PlanPoint(245.0, 171.0)),
        Place(4, "East junction", PlanPoint(745.0, 316.0)),
        Place(5, "Seminar room", PlanPoint(745.0, 472.0)),
        Place(6, "Library", PlanPoint(745.0, 171.0)),
        Place(7, "Example fire exit", PlanPoint(922.0, 316.0), PlaceKind.FireExit),
        // Routes end on marked corridors, so the corridor runs to the exit door itself.
        Place(8, "East exit door", PlanPoint(905.0, 316.0)),
    ),
    corridors = listOf(Corridor(1, 2), Corridor(2, 3), Corridor(2, 4), Corridor(4, 5), Corridor(4, 6), Corridor(4, 8)),
    alignment = Alignment(PlanPoint(110.0, 316.0), 28.0, 0.0),
    building = "Example campus",
    level = "Ground floor",
)

private fun sampleImage(): Bitmap {
    val bitmap = createBitmap(sample.width, sample.height)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.drawColor(Color.rgb(235, 241, 233))
    paint.color = Color.WHITE
    canvas.drawRect(65f, 75f, 935f, 565f, paint)
    paint.color = Color.rgb(221, 234, 228)
    canvas.drawRect(65f, 75f, 935f, 270f, paint)
    paint.color = Color.rgb(232, 228, 213)
    canvas.drawRect(65f, 365f, 935f, 565f, paint)
    paint.color = Color.rgb(65, 85, 76)
    paint.strokeWidth = 6f
    fun wall(x: Int, y: Int, x2: Int, y2: Int) = canvas.drawLine(x.toFloat(), y.toFloat(), x2.toFloat(), y2.toFloat(), paint)
    wall(65, 75, 935, 75)
    wall(65, 565, 935, 565)
    for (x in listOf(65, 935)) {
        wall(x, 75, x, 292)
        wall(x, 341, x, 565)
    }
    for (y in listOf(270, 365)) {
        wall(65, y, 219, y)
        wall(272, y, 719, y)
        wall(771, y, 935, y)
    }
    wall(500, 75, 500, 270)
    wall(500, 365, 500, 565)
    paint.textSize = 23f
    paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    canvas.drawText("DESIGN STUDIO", 101f, 122f, paint)
    canvas.drawText("LIBRARY", 544f, 122f, paint)
    canvas.drawText("WORKSHOP", 101f, 528f, paint)
    canvas.drawText("SEMINAR ROOM", 544f, 528f, paint)
    return bitmap
}

class FloorStore(private val application: Application) {
    private val folder = File(application.noBackupFilesDir, "floor-plans").apply { mkdirs() }
    private val catalog = AtomicFile(File(folder, "floors.json"))
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): Atlas {
        val bytes = try { catalog.readFully() } catch (_: java.io.FileNotFoundException) {
            return Atlas(sample.id, listOf(sample))
        }
        return json.decodeFromString<Atlas>(bytes.decodeToString())
    }

    fun save(atlas: Atlas) {
        val bytes = json.encodeToString(atlas).encodeToByteArray()
        val stream = catalog.startWrite()
        try {
            stream.write(bytes)
            catalog.finishWrite(stream)
        } catch (e: Exception) {
            catalog.failWrite(stream)
            throw e
        }
    }

    fun image(floor: FloorPlan): Bitmap {
        if (floor.id == sample.id) return sampleImage()
        return android.graphics.BitmapFactory.decodeFile(File(folder, floor.id + ".png").path)
            ?: throw IOException("The saved floor image could not be opened.")
    }

    fun import(atlas: Atlas, uri: Uri, name: String, building: String, page: Int, pdf: Boolean): Pair<Atlas, Bitmap> {
        require(name.isNotBlank()) { "Give this floor a name." }
        val resolver = application.contentResolver
        val bitmap = if (pdf) pdfPage(resolver, uri, page) else {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val (width, height) = renderSize(info.size.width, info.size.height)
                decoder.setTargetSize(width, height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            }.let { decoded ->
                val canvasBitmap = createBitmap(decoded.width, decoded.height)
                val canvas = Canvas(canvasBitmap)
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(decoded, null, android.graphics.Rect(0, 0, decoded.width, decoded.height), null)
                decoded.recycle()
                canvasBitmap
            }
        }
        val floor = FloorPlan(UUID.randomUUID().toString(), name.trim(), bitmap.width, bitmap.height,
            building = building.trim().take(80).ifEmpty { null })
        return storeImage(atlas, floor, bitmap)
    }

    fun published(atlas: Atlas, base: String, revision: String): Pair<Atlas, Bitmap> {
        val (remote, bitmap) = CampusConnection.published(base, revision)
        // Use a new local image until the catalog commit succeeds, including on repeated downloads.
        return storeImage(atlas, remote.copy(id = UUID.randomUUID().toString()), bitmap)
    }

    private fun storeImage(atlas: Atlas, floor: FloorPlan, bitmap: Bitmap): Pair<Atlas, Bitmap> {
        val previous = atlas.floors.filter { floor.publicationKey != null &&
            it.publicationKey == floor.publicationKey && it.serviceOrigin == floor.serviceOrigin }
        val updated = Atlas(floor.id, (atlas.floors - previous.toSet()) + floor)
        val file = File(folder, floor.id + ".png")
        try {
            file.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not save the floor image.")
                it.fd.sync()
            }
            save(updated)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        previous.forEach { File(folder, it.id + ".png").delete() }
        return updated to bitmap
    }

    private fun pdfPage(resolver: ContentResolver, uri: Uri, page: Int): Bitmap {
        // Some document providers supply a pipe. PdfRenderer needs a seekable file.
        val file = File.createTempFile("floor-", ".pdf", application.cacheDir)
        try {
            val source = resolver.openInputStream(uri) ?: throw IOException("Could not open that PDF.")
            source.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        require(total <= 96L * 1024 * 1024) { "Choose a PDF smaller than 96 MB or export the floor as an image." }
                        output.write(buffer, 0, count)
                    }
                }
            }
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { document ->
                    require(page in 1..document.pageCount) { "Choose a page from 1 to " + document.pageCount + "." }
                    document.openPage(page - 1).use { sheet ->
                        val (width, height) = renderSize(sheet.width, sheet.height, upscale = true)
                        val bitmap = createBitmap(width, height)
                        bitmap.eraseColor(Color.WHITE)
                        sheet.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return bitmap
                    }
                }
            }
        } finally { file.delete() }
    }

    private fun renderSize(w: Int, h: Int, upscale: Boolean = false): Pair<Int, Int> {
        require(w > 0 && h > 0) { "The drawing has an invalid size." }
        val ratio = 2000.0 / maxOf(w, h)
        val scale = if (upscale) ratio else minOf(1.0, ratio)
        return (w * scale).roundToInt().coerceAtLeast(1) to (h * scale).roundToInt().coerceAtLeast(1)
    }
}

class NavigatorModel(app: Application) : AndroidViewModel(app) {
    private val store = FloorStore(app)
    var atlas by mutableStateOf<Atlas?>(null)
        private set
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var suggestions by mutableStateOf<List<Corridor>>(emptyList())
        private set

    init { reload() }

    private fun runJob(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "The drawing could not be opened or saved." }
            finally { busy = false }
        }
    }

    fun reload() = runJob {
        val (loaded, image) = withContext(Dispatchers.IO) { store.load().let { it to store.image(it.active) } }
        bitmap = image
        atlas = loaded
        suggestions = emptyList()
    }

    fun select(id: String) = runJob {
        val next = checkNotNull(atlas).copy(selected = id)
        val image = withContext(Dispatchers.IO) { store.image(next.active).also { store.save(next) } }
        bitmap = image
        atlas = next
        suggestions = emptyList()
    }

    fun import(uri: Uri, name: String, building: String, page: Int, pdf: Boolean, done: () -> Unit) = runJob {
        val original = checkNotNull(atlas)
        val (next, image) = withContext(Dispatchers.IO) { store.import(original, uri, name, building, page, pdf) }
        bitmap = image
        atlas = next
        suggestions = emptyList()
        done()
    }

    fun edit(floor: FloorPlan) = runJob {
        val original = checkNotNull(atlas)
        if (original.selected != floor.id || original.active.publicationKey != null) return@runJob
        val next = original.copy(floors = original.floors.map { if (it.id == floor.id) floor else it })
        withContext(Dispatchers.IO) { store.save(next) }
        atlas = next
        suggestions = emptyList()
    }

    fun suggest() = runJob {
        val floor = checkNotNull(atlas).active
        val image = checkNotNull(bitmap)
        suggestions = withContext(Dispatchers.Default) {
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            suggestCorridors(floor, pixels)
        }
        if (suggestions.isEmpty()) message = "No additional clear links found. Use Link places to trace a corridor manually."
    }

    fun dismissSuggestions() { suggestions = emptyList() }
    fun omit(corridor: Corridor) { suggestions = suggestions - corridor }

    fun download(base: String, revision: String) = runJob {
        val current = checkNotNull(atlas)
        val (next, image) = withContext(Dispatchers.IO) { store.published(current, base, revision) }
        bitmap = image
        atlas = next
        suggestions = emptyList()
    }
}
