package com.safestitch.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/** How the PDF report presents the company: name and logo in the title bar, and a footer line on every page. */
data class ReportBranding(
    val companyName: String = DEFAULT_NAME,
    val footerText: String = "",
    val logoFile: File? = null,
) {
    companion object {
        const val DEFAULT_NAME = "SafeStitch"
        const val MAX_NAME = 40
        const val MAX_FOOTER = 90
        val DEFAULT = ReportBranding()
    }
}

/** Stores the [ReportBranding] an admin sets (Admin tools › Report branding). Works offline; nothing is uploaded. */
class BrandingStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("safestitch_branding", Context.MODE_PRIVATE)
    private val logo = File(appContext.filesDir, "branding/logo.png")

    fun current(): ReportBranding = ReportBranding(
        companyName = prefs.getString(KEY_NAME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: ReportBranding.DEFAULT_NAME,
        footerText = prefs.getString(KEY_FOOTER, null)?.trim().orEmpty(),
        logoFile = logo.takeIf { it.isFile },
    )

    fun save(companyName: String, footerText: String) = prefs.edit {
        putString(KEY_NAME, companyName.trim().take(ReportBranding.MAX_NAME))
        putString(KEY_FOOTER, footerText.trim().take(ReportBranding.MAX_FOOTER))
    }

    /** Copies the picked image as the logo (PNG, at most 512 px, transparency kept). Returns an error message or null. */
    suspend fun setLogo(source: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching "That file is not a picture."
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= LOGO_MAX) sample *= 2
            val decoded = resolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: return@runCatching "Could not read the picture."
            val scale = minOf(1f, LOGO_MAX.toFloat() / max(decoded.width, decoded.height))
            val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true) else decoded
            logo.parentFile?.mkdirs()
            val temp = File(logo.parentFile, "logo.png.tmp")
            FileOutputStream(temp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
            if (!temp.renameTo(logo)) "Could not save the logo." else null
        }.getOrElse { "Could not use that picture: ${it.message}" }
    }

    fun clearLogo() {
        logo.delete()
    }

    private companion object {
        const val KEY_NAME = "companyName"
        const val KEY_FOOTER = "footerText"
        const val LOGO_MAX = 512
    }
}
