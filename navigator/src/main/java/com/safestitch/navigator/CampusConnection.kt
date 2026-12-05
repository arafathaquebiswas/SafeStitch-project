package com.safestitch.navigator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.CookieManager
import androidx.core.content.FileProvider
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

internal object CampusConnection {
    val id = Regex("[a-f0-9]{32}")
    private val json = Json { ignoreUnknownKeys = true }

    fun origin(input: String): String {
        val uri = URI(input.trim())
        val host = uri.host?.lowercase(Locale.ROOT)
        require(!host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && (uri.port == -1 || uri.port in 1..65535)) {
            "Enter the service address, including https:// and the host."
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "https" || (BuildConfig.DEBUG && scheme == "http" && host in setOf("10.0.2.2", "127.0.0.1", "localhost"))) {
            "Use an HTTPS address for the campus service."
        }
        return URI(scheme, null, host, uri.port, null, null, null).toString()
    }

    fun saved(context: Context): String = context.getSharedPreferences("campus-service", Context.MODE_PRIVATE)
        .getString("origin", if (BuildConfig.DEBUG) "http://10.0.2.2:8766" else "").orEmpty()

    fun save(context: Context, value: String) {
        context.getSharedPreferences("campus-service", Context.MODE_PRIVATE).edit().putString("origin", origin(value)).apply()
    }

    fun sameOrigin(uri: Uri, base: String): Boolean = runCatching {
        origin(uri.buildUpon().path("").clearQuery().fragment(null).build().toString()) == base
    }.getOrDefault(false)

    fun temp(context: Context, suffix: String): File {
        val dir = File(context.cacheDir, "campus-files").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 86400000L
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        return File.createTempFile("campus-", suffix, dir)
    }

    fun fileUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".files", file)

    fun get(base: String, path: String, type: String, maxBytes: Int, out: OutputStream, authenticated: Boolean = false) {
        val address = origin(base) + path
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 35000
            conn.setRequestProperty("Accept", type)
            if (authenticated) CookieManager.getInstance().getCookie(address)?.let { conn.setRequestProperty("Cookie", it) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("The campus service returned HTTP " + code + ". Reopen the record and try again.")
            if (conn.contentType?.substringBefore(';') != type) throw IOException("The service did not return the expected file.")
            conn.inputStream.use { input ->
                val buffer = ByteArray(32768)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    total += count
                    if (total > maxBytes) throw IOException("This file is too large to open on the device.")
                    out.write(buffer, 0, count)
                }
            }
        } finally { conn.disconnect() }
    }

    fun published(base: String, revision: String): Pair<FloorPlan, Bitmap> {
        require(id.matches(revision))
        val info = java.io.ByteArrayOutputStream()
        get(base, "/api/floors/" + revision, "application/json", 1024*1024, info)
        val floor = json.decodeFromString<FloorPlan>(info.toString("UTF-8")).copy(serviceOrigin=origin(base))
        require(floor.revisionId == revision && floor.id == revision && !floor.publicationKey.isNullOrBlank() &&
            floor.width in 1..2000 && floor.height in 1..2000) { "Invalid published floor." }
        val image = java.io.ByteArrayOutputStream()
        get(base,"/plans/" + revision + "/drawing.png", "image/png", 16*1024*1024, image)
        val bytes = image.toByteArray()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth == floor.width && bounds.outHeight == floor.height) { "The floor image and map dimensions differ." }
        return floor to (BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: throw IOException("Cannot decode the floor image."))
    }
}
