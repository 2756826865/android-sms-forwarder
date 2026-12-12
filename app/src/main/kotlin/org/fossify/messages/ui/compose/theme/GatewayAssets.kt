package org.fossify.messages.ui.compose.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class GatewayAsset(val fileName: String) {
    WALLPAPER("gateway-wallpaper.jpg"), FONT("gateway-font");

    fun file(context: Context) = File(context.noBackupFilesDir, fileName)

    /** Validate and downsample off the UI thread before replacing the previous asset. */
    fun install(context: Context, uri: Uri) {
        require(uri.scheme == "content")
        val destination = file(context)
        val staged = File.createTempFile("custom", ".tmp", context.noBackupFilesDir)
        try {
            if (this == FONT) {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    staged.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 32 * 1024 * 1024)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                requireNotNull(Typeface.Builder(staged).build())
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
                val resolver = context.contentResolver
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                require(opts.outWidth > 0 && opts.outHeight > 0)
                while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2048) {
                    opts.inSampleSize *= 2
                }
                opts.inJustDecodeBounds = false
                val rotation = runCatching {
                    resolver.openInputStream(uri)?.use {
                        when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> 90
                            ExifInterface.ORIENTATION_ROTATE_180 -> 180
                            ExifInterface.ORIENTATION_ROTATE_270 -> 270
                            else -> 0
                        }
                    }
                }.getOrNull() ?: 0
                val decoded = requireNotNull(resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                })
                val bitmap = if (rotation == 0) decoded else {
                    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                        .also { if (it !== decoded) decoded.recycle() }
                }
                try {
                    staged.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                } finally {
                    bitmap.recycle()
                }
            }
            check(staged.renameTo(destination))
        } finally {
            staged.delete()
        }
    }
}

@Composable
internal fun GatewayWallpaper() {
    val settings = LocalAppearance.current
    if (settings.wallpaper == 0L) return
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, settings.wallpaper) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(GatewayAsset.WALLPAPER.file(context).path)
        }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = settings.wallpaperOpacity / 100f,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun gatewayTypography(settings: Appearance): Typography {
    val context = LocalContext.current
    val family = when (settings.font) {
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        "custom" -> {
            val font by produceState<FontFamily?>(null, settings.fontRevision) {
                value = withContext(Dispatchers.IO) {
                    runCatching { Typeface.Builder(GatewayAsset.FONT.file(context)).build()?.let { FontFamily(it) } }.getOrNull()
                }
            }
            font
        }
        else -> null
    }
    return remember(family) {
        val base = Typography()
        if (family == null) base else base.copy(
            displaySmall = base.displaySmall.copy(fontFamily = family),
            displayMedium = base.displayMedium.copy(fontFamily = family),
            displayLarge = base.displayLarge.copy(fontFamily = family),
            headlineSmall = base.headlineSmall.copy(fontFamily = family),
            headlineMedium = base.headlineMedium.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family),
            titleSmall = base.titleSmall.copy(fontFamily = family),
            titleMedium = base.titleMedium.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family),
            bodySmall = base.bodySmall.copy(fontFamily = family),
            bodyMedium = base.bodyMedium.copy(fontFamily = family),
            bodyLarge = base.bodyLarge.copy(fontFamily = family),
            labelSmall = base.labelSmall.copy(fontFamily = family),
            labelMedium = base.labelMedium.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family),
        )
    }
}

internal fun restoreAppearanceAssets(
    imported: Map<String, Any>,
    local: Map<String, *>,
    usable: (GatewayAsset) -> Boolean,
): Map<String, Any> = imported.toMutableMap().apply {
    fun retain(key: String, asset: GatewayAsset) {
        remove(key)
        val revision = local[key] as? Long ?: return
        if (revision != 0L && usable(asset)) put(key, revision)
    }
    retain("wallpaper_revision", GatewayAsset.WALLPAPER)
    retain("font_revision", GatewayAsset.FONT)
    if (get("font") == "custom" && !containsKey("font_revision")) put("font", "system")
}

internal fun GatewayAsset.isUsable(context: Context): Boolean = runCatching {
    val source = file(context)
    if (!source.isFile) return@runCatching false
    when (this) {
        GatewayAsset.FONT -> Typeface.Builder(source).build() != null
        GatewayAsset.WALLPAPER -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.path, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        }
    }
}.getOrDefault(false)
