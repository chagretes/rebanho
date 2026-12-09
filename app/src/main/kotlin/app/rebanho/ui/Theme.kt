package app.rebanho.ui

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.protocol.Terminal

object Palette {
    val bg = Color(0xFF0E1116)
    val surface = Color(0xFF161B22)
    val surface2 = Color(0xFF1F2630)
    val surface3 = Color(0xFF2A3340)
    val line = Color(0xFF30363D)
    val text = Color(0xFFE6EDF3)
    val muted = Color(0xFF8B949E)
    val accent = Color(0xFF7FD48B)
    val blocked = Color(0xFFF0883E)
    val error = Color(0xFFF85149)
    val working = Color(0xFF58A6FF)
    val done = Color(0xFF7FD48B)
    val idle = Color(0xFF6E7681)
}

@Composable
fun RebanhoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.accent,
            onPrimary = Palette.bg,
            secondary = Palette.working,
            background = Palette.bg,
            onBackground = Palette.text,
            surface = Palette.surface,
            onSurface = Palette.text,
            surfaceVariant = Palette.surface2,
            onSurfaceVariant = Palette.muted,
            outline = Palette.line,
            error = Palette.error,
        ),
    ) {
        // Text without an explicit color reads light on the dark background.
        CompositionLocalProvider(LocalContentColor provides Palette.text, content = content)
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
        "permission" -> "pedindo permissão"
        "question" -> "perguntou algo"
        "auth" -> "precisa de login"
        else -> "esperando você"
    }
    "error" -> "erro"
    "working" -> t.status?.progress?.let { "trabalhando $it%" } ?: "trabalhando"
    "done" -> "pronto"
    "idle" -> "ocioso"
    null -> t.foreground?.name?.takeIf { it.isNotBlank() } ?: "shell"
    else -> t.statusWord!!
}

/** A status dot that breathes while the agent works. */
@Composable
fun StatusDot(word: String?, size: Dp = 10.dp) {
    val color = statusColor(word)
    val alpha = if (word == "working") {
        val pulse = rememberInfiniteTransition(label = "pulse")
        val a by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
        a
    } else 1f
    Box(Modifier.size(size).alpha(alpha).clip(CircleShape).background(color))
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

val Mono = FontFamily.Monospace

fun ago(ms: Long?): String {
    if (ms == null || ms <= 0) return ""
    val s = ((System.currentTimeMillis() - ms) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "agora"
        s < 3600 -> "há ${s / 60} min"
        s < 86400 -> "há ${s / 3600} h"
        else -> "há ${s / 86400} d"
    }
}
