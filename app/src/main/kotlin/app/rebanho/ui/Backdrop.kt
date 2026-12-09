package app.rebanho.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** The app's background: a color, a gradient, an aurora, a pattern or a photo; screens draw over it. */
@Composable
fun AppBackdrop(modifier: Modifier = Modifier, backdrop: Backdrop = Looks.state.value.backdrop, content: @Composable BoxScope.() -> Unit = {}) {
    val bg = parseColor(backdrop.color) ?: Palette.bg
    Box(modifier.fillMaxSize().background(bg)) {
        when (backdrop.kind) {
            "gradient" -> {
                val c2 = parseColor(backdrop.color2) ?: lerp(bg, Palette.accent, 0.35f)
                Box(Modifier.fillMaxSize().drawBehind { drawGradient(bg, c2, backdrop.angle) })
            }
            "aurora" -> Box(Modifier.fillMaxSize().drawBehind { drawAurora() })
            "pattern" -> {
                val color = (parseColor(backdrop.color2) ?: Palette.accent).copy(alpha = backdrop.patternAlpha)
                Box(Modifier.fillMaxSize().drawBehind { drawPattern(backdrop.pattern, color, backdrop.patternSize) })
            }
            "image" -> BackdropImage(backdrop, bg)
        }
        content()
    }
}

private fun DrawScope.drawGradient(a: Color, b: Color, angle: Int) {
    val rad = angle * PI / 180
    val dx = cos(rad).toFloat() * size.width / 2
    val dy = sin(rad).toFloat() * size.height / 2
    val c = center
    drawRect(Brush.linearGradient(listOf(a, b), start = Offset(c.x - dx, c.y - dy), end = Offset(c.x + dx, c.y + dy)))
}

private fun DrawScope.drawAurora() {
    val r = max(size.width, size.height)
    val a = if (Palette.dark) 0.30f else 0.22f
    listOf(
        Triple(Palette.accent, Offset(size.width * 0.15f, size.height * 0.08f), 0.75f),
        Triple(Palette.working, Offset(size.width * 0.95f, size.height * 0.35f), 0.65f),
        Triple(Palette.blocked, Offset(size.width * 0.35f, size.height * 1.02f), 0.7f),
    ).forEach { (color, at, k) ->
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = a), Color.Transparent), at, r * k), r * k, at)
    }
}

/** Draws the pattern opaque in a layer and fades the layer once, so overlapping shapes don't darken. */
private fun DrawScope.drawPattern(kind: String, color: Color, scale: Float) {
    drawIntoCanvas { canvas ->
        canvas.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = color.alpha })
        drawPatternShapes(kind, color.copy(alpha = 1f), scale)
        canvas.restore()
    }
}

private fun DrawScope.drawPatternShapes(kind: String, color: Color, scale: Float) {
    val step = 28f * density * scale
    val w = size.width
    val h = size.height
    when (kind) {
        "grid" -> {
            var x = 0f
            while (x < w) { drawLine(color, Offset(x, 0f), Offset(x, h), density); x += step }
            var y = 0f
            while (y < h) { drawLine(color, Offset(0f, y), Offset(w, y), density); y += step }
        }
        "diagonal" -> {
            var x = -h
            while (x < w) { drawLine(color, Offset(x, h), Offset(x + h, 0f), 1.5f * density); x += step * 0.7f }
        }
        "plus" -> grid(step * 1.4f) { at, row ->
            val s = 4f * density * scale
            val p = if (row % 2 == 0) at else at + Offset(step * 0.7f, 0f)
            drawLine(color, p - Offset(s, 0f), p + Offset(s, 0f), 1.6f * density, StrokeCap.Round)
            drawLine(color, p - Offset(0f, s), p + Offset(0f, s), 1.6f * density, StrokeCap.Round)
        }
        "waves" -> {
            var y = step / 2
            val amp = step * 0.18f
            while (y < h + step) {
                val path = Path()
                var x = 0f
                path.moveTo(0f, y)
                while (x <= w) { path.lineTo(x, y + sin(x / step * 2 * PI).toFloat() * amp); x += 6f }
                drawPath(path, color, style = Stroke(1.6f * density))
                y += step * 0.8f
            }
        }
        "sheep" -> grid(step * 2.4f) { at, row ->
            val p = if (row % 2 == 0) at else at + Offset(step * 1.2f, 0f)
            drawSheep(p, 7f * density * scale, color)
        }
        else -> grid(step) { at, row ->
            val p = if (row % 2 == 0) at else at + Offset(step / 2, 0f)
            drawCircle(color, 2.2f * density * scale, p)
        }
    }
}

private inline fun DrawScope.grid(step: Float, draw: (Offset, Int) -> Unit) {
    var row = 0
    var y = step / 2
    while (y < size.height + step) {
        var x = step / 2 - step
        while (x < size.width + step) { draw(Offset(x, y), row); x += step }
        y += step * 0.85f
        row++
    }
}

/** The mark in miniature: three puffs of wool, a head with a prompt, two legs. */
private fun DrawScope.drawSheep(at: Offset, u: Float, color: Color) {
    drawLine(color, at + Offset(-0.55f * u, 0.55f * u), at + Offset(-0.55f * u, 1.2f * u), 0.3f * u, StrokeCap.Round)
    drawLine(color, at + Offset(0.45f * u, 0.55f * u), at + Offset(0.45f * u, 1.2f * u), 0.3f * u, StrokeCap.Round)
    // Wool: wider than tall.
    drawCircle(color, 0.6f * u, at + Offset(-0.9f * u, 0.05f * u))
    drawCircle(color, 0.7f * u, at + Offset(-0.3f * u, -0.25f * u))
    drawCircle(color, 0.7f * u, at + Offset(0.35f * u, -0.2f * u))
    drawCircle(color, 0.6f * u, at + Offset(0.85f * u, 0.1f * u))
    drawRoundRect(color, at + Offset(-1.2f * u, -0.1f * u), Size(2.4f * u, 0.75f * u), CornerRadius(0.37f * u))
    // Head: a small terminal, apart from the wool.
    drawRoundRect(color, at + Offset(1.3f * u, -0.5f * u), Size(0.95f * u, 0.8f * u), CornerRadius(0.22f * u))
}

@Composable
private fun BackdropImage(b: Backdrop, bg: Color) {
    val version = Looks.imageVersion.value
    val image: ImageBitmap? = remember(version, b.blur) { loadBackdrop(b.blur) }
    if (image != null) {
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
        Box(Modifier.fillMaxSize().background(bg.copy(alpha = b.dim)))
    }
}

/** The saved photo, blurred by shrinking it and scaling it back with filtering (cheap and works on Android 9). */
private fun loadBackdrop(blur: Int): ImageBitmap? {
    val f = Looks.imageFile
    if (!f.exists()) return null
    val src = BitmapFactory.decodeFile(f.path) ?: return null
    if (blur <= 0) return src.asImageBitmap()
    val factor = intArrayOf(1, 10, 22, 44)[blur.coerceIn(0, 3)]
    val tiny = Bitmap.createScaledBitmap(src, (src.width / factor).coerceAtLeast(2), (src.height / factor).coerceAtLeast(2), true)
    val soft = Bitmap.createScaledBitmap(tiny, (src.width / 4).coerceAtLeast(2), (src.height / 4).coerceAtLeast(2), true)
    return soft.asImageBitmap()
}

/** Copies a picked photo into app storage (at most 2048 px) and makes it the backdrop. */
fun importBackdrop(context: Context, uri: Uri): Boolean = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    val bmp = context.contentResolver.openInputStream(uri)!!.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return false
    val rotated = rotateByExif(context, uri, bmp)
    Looks.imageFile.outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    Looks.imageVersion.value++
    true
}.getOrDefault(false)

private fun rotateByExif(context: Context, uri: Uri, bmp: Bitmap): Bitmap {
    val deg = runCatching {
        context.contentResolver.openInputStream(uri)!!.use {
            when (androidx.exifinterface.media.ExifInterface(it).getAttributeInt(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1)) {
                6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
            }
        }
    }.getOrDefault(0f)
    if (deg == 0f) return bmp
    val m = android.graphics.Matrix().apply { postRotate(deg) }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
}
