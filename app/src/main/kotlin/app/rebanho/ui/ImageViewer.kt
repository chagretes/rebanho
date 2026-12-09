package app.rebanho.ui

import app.rebanho.data.describeSshMessage
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.rebanho.L10n
import app.rebanho.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Longest side decoded: the Note 8 is 2960 px tall, and zoom wants a little more. */
private const val MAX_SIDE = 4096

private sealed interface Loaded {
    data object Loading : Loaded
    class Ready(val bitmap: Bitmap, val bytes: ByteArray) : Loaded
    class Failed(val message: String) : Loaded
}

/**
 * An image file from the Mac, full screen: pinch to zoom, drag to pan, double tap to zoom in or
 * back out, share to send it on (gallery, chat...). [load] reads the bytes over SSH.
 */
@Composable
fun ImageViewer(path: String, load: suspend () -> ByteArray, onClose: () -> Unit) {
    val context = LocalContext.current
    var state by remember(path) { mutableStateOf<Loaded>(Loaded.Loading) }
    LaunchedEffect(path) {
        state = try {
            withContext(Dispatchers.IO) {
                val bytes = load()
                val bitmap = decode(bytes) ?: throw java.io.IOException(L10n.str(R.string.main_not_an_image))
                Loaded.Ready(bitmap, bytes)
            }
        } catch (e: Exception) {
            Loaded.Failed(e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            Loaded.Failed(L10n.str(R.string.main_image_too_big))
        }
    }

    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (val s = state) {
                Loaded.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Palette.accent)
                is Loaded.Failed -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.main_cannot_open), color = Color.White, fontSize = 18.sp)
                    Text(s.message, color = Palette.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                }
                is Loaded.Ready -> Image(
                    bitmap = s.bitmap.asImageBitmap(),
                    contentDescription = path,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(path) {
                            detectTapGestures(onDoubleTap = { at ->
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    // Zoom in around the tapped point.
                                    scale = 2.5f
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    offset = (center - at) * 1.5f
                                }
                            })
                        }
                        .pointerInput(path) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 8f)
                                offset = if (scale == 1f) Offset.Zero else offset + pan
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
            }

            Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(path.substringAfterLast('/'), color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val ready = state as? Loaded.Ready
                    val detail = if (ready != null) "${ready.bitmap.width}×${ready.bitmap.height} · ${ready.bytes.size / 1024} KB" else path
                    Text(detail, color = Palette.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val ready = state as? Loaded.Ready
                if (ready != null) {
                    IconButton(onClick = { share(context, path, ready.bytes) }) {
                        Icon(Icons.Filled.Share, stringResource(R.string.main_share), tint = Color.White)
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.main_close), tint = Color.White) }
            }
        }
    }
}

private fun decode(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (maxOf(bounds.outWidth, bounds.outHeight) / opts.inSampleSize > MAX_SIDE) opts.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

/** Writes the original bytes to the app's cache and offers them to other apps. */
private fun share(context: android.content.Context, path: String, bytes: ByteArray) {
    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, path.substringAfterLast('/'))
    file.writeBytes(bytes)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val type = context.contentResolver.getType(uri) ?: "image/*"
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, L10n.str(R.string.main_no_app_images), Toast.LENGTH_SHORT).show()
    }
}
