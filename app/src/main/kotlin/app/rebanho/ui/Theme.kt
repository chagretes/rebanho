package app.rebanho.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.protocol.Terminal

/** The colors in force. Compose state: changing the look (Looks.set) redraws everything that reads them. */
object Palette {
    var dark by mutableStateOf(true)
    var bg by mutableStateOf(Color(0xFF0E1116))
    var surface by mutableStateOf(Color(0xFF161B22))
    var surface2 by mutableStateOf(Color(0xFF1F2630))
    var surface3 by mutableStateOf(Color(0xFF2A3340))
    var line by mutableStateOf(Color(0xFF30363D))
    var text by mutableStateOf(Color(0xFFE6EDF3))
    var muted by mutableStateOf(Color(0xFF8B949E))
    var accent by mutableStateOf(Color(0xFF7FD48B))
    /** Text on the accent color. */
    var onAccent by mutableStateOf(Color(0xFF0E1116))
    var blocked by mutableStateOf(Color(0xFFF0883E))
    var error by mutableStateOf(Color(0xFFF85149))
    var working by mutableStateOf(Color(0xFF58A6FF))
    var done by mutableStateOf(Color(0xFF7FD48B))
    var idle by mutableStateOf(Color(0xFF6E7681))
    var termBg by mutableStateOf(Color(0xFF0E1116))
    var roundness by mutableFloatStateOf(1f)
    var panels by mutableFloatStateOf(1f)
    var animations by mutableStateOf(true)
    var uiFont by mutableStateOf<FontFamily>(FontFamily.Default)
    var monoFont by mutableStateOf<FontFamily>(FontFamily.Monospace)
}

/** A corner radius scaled by the person's roundness setting. */
fun rounded(dp: Int) = RoundedCornerShape((dp * Palette.roundness).dp)

@Composable
fun RebanhoTheme(content: @Composable () -> Unit) {
    val look = Looks.state.value
    val scheme = if (Palette.dark) darkColorScheme(
        primary = Palette.accent, onPrimary = Palette.onAccent, secondary = Palette.working,
        background = Palette.bg, onBackground = Palette.text, surface = Palette.surface.copy(alpha = 1f), onSurface = Palette.text,
        surfaceVariant = Palette.surface2.copy(alpha = 1f), onSurfaceVariant = Palette.muted, outline = Palette.line, error = Palette.error,
        surfaceContainerHigh = lerp(Palette.bg, Palette.text, 0.09f), surfaceContainerHighest = lerp(Palette.bg, Palette.text, 0.12f),
    ) else lightColorScheme(
        primary = Palette.accent, onPrimary = Palette.onAccent, secondary = Palette.working,
        background = Palette.bg, onBackground = Palette.text, surface = Palette.surface.copy(alpha = 1f), onSurface = Palette.text,
        surfaceVariant = Palette.surface2.copy(alpha = 1f), onSurfaceVariant = Palette.muted, outline = Palette.line, error = Palette.error,
        surfaceContainerHigh = lerp(Palette.bg, Palette.text, 0.05f), surfaceContainerHighest = lerp(Palette.bg, Palette.text, 0.08f),
    )
    val base = MaterialTheme.typography
    val font = Palette.uiFont
    val type = remember(font) {
        base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = font), displayMedium = base.displayMedium.copy(fontFamily = font),
            displaySmall = base.displaySmall.copy(fontFamily = font), headlineLarge = base.headlineLarge.copy(fontFamily = font),
            headlineMedium = base.headlineMedium.copy(fontFamily = font), headlineSmall = base.headlineSmall.copy(fontFamily = font),
            titleLarge = base.titleLarge.copy(fontFamily = font), titleMedium = base.titleMedium.copy(fontFamily = font),
            titleSmall = base.titleSmall.copy(fontFamily = font), bodyLarge = base.bodyLarge.copy(fontFamily = font),
            bodyMedium = base.bodyMedium.copy(fontFamily = font), bodySmall = base.bodySmall.copy(fontFamily = font),
            labelLarge = base.labelLarge.copy(fontFamily = font), labelMedium = base.labelMedium.copy(fontFamily = font),
            labelSmall = base.labelSmall.copy(fontFamily = font),
        )
    }
    val density = LocalDensity.current
    val scaled = remember(density, look.uiScale, look.textScale) {
        Density(density.density * look.uiScale, density.fontScale * look.textScale)
    }
    MaterialTheme(colorScheme = scheme, typography = type) {
        // Text without an explicit color takes the theme's text color.
        CompositionLocalProvider(
            LocalContentColor provides Palette.text,
            LocalDensity provides scaled,
            LocalTextStyle provides LocalTextStyle.current.copy(fontFamily = font),
            content = content,
        )
    }
}

fun statusColor(word: String?): Color = when (word) {
    "blocked" -> Palette.blocked
    "error" -> Palette.error
    "working" -> Palette.working
    "done" -> Palette.done
    "idle" -> Palette.idle
    null -> Palette.idle
    else -> Palette.muted
}

fun statusLabel(t: Terminal): String = when (t.statusWord) {
    "blocked" -> when (t.status?.kind) {
        "permission" -> L10n.str(R.string.look_status_permission)
        "question" -> L10n.str(R.string.look_status_question)
        "auth" -> L10n.str(R.string.look_status_auth)
        else -> L10n.str(R.string.look_status_waiting)
    }
    "error" -> L10n.str(R.string.look_status_error)
    "working" -> t.status?.progress?.let { L10n.str(R.string.look_status_working_progress, it.toString()) } ?: L10n.str(R.string.look_status_working)
    "done" -> L10n.str(R.string.look_status_done)
    "idle" -> L10n.str(R.string.look_status_idle)
    null -> t.foreground?.name?.takeIf { it.isNotBlank() } ?: "shell"
    else -> t.statusWord!!
}

/** A status dot that breathes while the agent works. */
@Composable
fun StatusDot(word: String?, size: Dp = 10.dp) {
    val color = statusColor(word)
    if (word == "working" && Palette.animations) {
        val pulse = rememberInfiniteTransition(label = "pulse")
        val a = pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
        // Read while drawing only: each frame repaints the dot, without recomposing or measuring.
        Box(Modifier.size(size).graphicsLayer { alpha = a.value }.clip(CircleShape).background(color))
    } else {
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

@Composable
fun StatusChip(t: Terminal) {
    val color = statusColor(t.statusWord)
    Text(
        statusLabel(t),
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** The monospaced font chosen for the terminal (also used for keys and code in the UI). */
val Mono: FontFamily get() = Palette.monoFont

fun ago(ms: Long?): String {
    if (ms == null || ms <= 0) return ""
    val s = ((System.currentTimeMillis() - ms) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> L10n.str(R.string.look_ago_now)
        s < 3600 -> L10n.str(R.string.look_ago_minutes, s / 60)
        s < 86400 -> L10n.str(R.string.look_ago_hours, s / 3600)
        else -> L10n.str(R.string.look_ago_days, s / 86400)
    }
}
