package app.rebanho.term

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.HcApi
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sends an image the way Herdr's own clients do: the bytes land in a file beside the terminal
 * (`terminal.put`), then the path is pasted, which agents like Claude Code read as an attachment.
 */
object ImageSender {
    /** Long side in pixels; agents downscale bigger images anyway. */
    private const val MAX_SIDE = 2400
    private const val SEND_AS_IS_BELOW = 3 * 1024 * 1024

    class Prepared(val name: String, val bytes: ByteArray)

    fun prepare(resolver: ContentResolver, uri: Uri): Prepared {
        val raw = resolver.openInputStream(uri)?.use { it.readBytes() } ?: error(L10n.str(R.string.core_image_read_failed))
        val mime = resolver.getType(uri) ?: ""
        val original = displayName(resolver, uri)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val longSide = maxOf(bounds.outWidth, bounds.outHeight)
        val orientation = runCatching { ExifInterface(raw.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            .let { if (it == ExifInterface.ORIENTATION_UNDEFINED) ExifInterface.ORIENTATION_NORMAL else it }
        val ext = when {
            mime.contains("png") -> "png"
            mime.contains("gif") -> "gif"
            mime.contains("webp") -> "webp"
            else -> "jpg"
        }

        // Small and upright: send exactly what was picked (keeps PNG screenshots crisp).
        if (raw.size <= SEND_AS_IS_BELOW && longSide <= MAX_SIDE && orientation == ExifInterface.ORIENTATION_NORMAL) {
            return Prepared(original ?: "imagem-$stamp.$ext", raw)
        }

        var sample = 1
        while (longSide / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error(L10n.str(R.string.core_image_unsupported))
        val scaled = scaleAndRotate(decoded, orientation)
        val keepPng = ext == "png"
        val out = ByteArrayOutputStream()
        scaled.compress(if (keepPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        val base = original?.substringBeforeLast('.') ?: "imagem-$stamp"
        return Prepared("$base.${if (keepPng) "png" else "jpg"}", out.toByteArray())
    }

    /** Puts the image beside the terminal and returns the path on the Mac. */
    suspend fun send(api: HcApi, terminal: String, image: Prepared): String =
        api.put(terminal, image.name, image.bytes).path

    private fun scaleAndRotate(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        val long = maxOf(src.width, src.height)
        if (long > MAX_SIDE) {
            val f = MAX_SIDE.toFloat() / long
            m.postScale(f, f)
        }
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
        }
        return if (m.isIdentity) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.takeIf { it.isNotBlank() }
}
