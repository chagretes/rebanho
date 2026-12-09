package app.rebanho.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rebanho.R
import app.rebanho.RebanhoApp
import kotlin.math.roundToInt

/** Themes, colors, backgrounds, fonts and sizes: everything about how the app looks, with a live preview. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val look = Looks.state.value
    var picking by remember { mutableStateOf<Pair<String, (String?) -> Unit>?>(null) }
    var importing by remember { mutableStateOf(false) }
    val photoFailed = stringResource(R.string.look_photo_open_failed)
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            if (importBackdrop(context, uri)) Looks.update { it.copy(backdrop = it.backdrop.copy(kind = "image"), panels = minOf(it.panels, 0.85f)) }
            else Toast.makeText(context, photoFailed, Toast.LENGTH_SHORT).show()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= 760.dp
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(Palette.surface).padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.look_back)) }
                Text(stringResource(R.string.look_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = { Looks.set(Looks.surprise()) }) { Icon(Icons.Filled.Casino, stringResource(R.string.look_surprise), tint = Palette.accent) }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.width(340.dp).padding(16.dp)) { Preview(look, compact = false) }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                        Sections(look, { picking = it }, { pickPhoto.launch("image/*") }, { importing = true })
                    }
                }
            } else {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { Preview(look, compact = true) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    Sections(look, { picking = it }, { pickPhoto.launch("image/*") }, { importing = true })
                }
            }
        }
    }

    picking?.let { (initial, done) ->
        ColorPickerDialog(initial, onDismiss = { picking = null }, onPick = { done(it); picking = null })
    }
    if (importing) ImportDialog(onDismiss = { importing = false })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Sections(look: Appearance, pick: (Pair<String, (String?) -> Unit>) -> Unit, pickPhoto: () -> Unit, import: () -> Unit) {
    val context = LocalContext.current
    val app = RebanhoApp.instance

    Section(stringResource(R.string.look_section_theme)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            THEMES.forEach { t ->
                ThemeCard(t, selected = t.id == look.theme) { Looks.update { it.copy(theme = t.id, colors = emptyMap(), accent = null) } }
            }
        }
    }

    Section(stringResource(R.string.look_section_accent)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Swatch(Color(theme(look.theme).accent), selected = look.accent == null, label = stringResource(R.string.look_accent_theme)) { Looks.update { it.copy(accent = null) } }
            ACCENTS.forEach { hex ->
                Swatch(parseColor(hex)!!, selected = look.accent.equals(hex, true)) { Looks.update { it.copy(accent = hex) } }
            }
            AddSwatch { pick((look.accent ?: Palette.accent.hex()) to { c -> Looks.update { it.copy(accent = c) } }) }
        }
    }

    Section(stringResource(R.string.look_section_background)) {
        val b = look.backdrop
        fun setB(f: (Backdrop) -> Backdrop) = Looks.update { it.copy(backdrop = f(it.backdrop)) }
        Chips(backdropKinds(), b.kind) { k ->
            if (k == "image" && !Looks.imageFile.exists()) pickPhoto()
            else Looks.update { it.copy(backdrop = it.backdrop.copy(kind = k), panels = if (k == "solid") 1f else minOf(it.panels, 0.88f)) }
        }
        when (b.kind) {
            "solid", "gradient" -> {
                ColorRow(stringResource(R.string.look_color), parseColor(b.color) ?: Palette.bg, b.color != null, { pick((b.color ?: Palette.bg.hex()) to { c -> setB { it.copy(color = c) } }) }) { setB { it.copy(color = null) } }
                if (b.kind == "gradient") {
                    ColorRow(stringResource(R.string.look_second_color), parseColor(b.color2) ?: androidx.compose.ui.graphics.lerp(Palette.bg, Palette.accent, 0.35f), b.color2 != null,
                        { pick((b.color2 ?: Palette.accent.hex()) to { c -> setB { it.copy(color2 = c) } }) }) { setB { it.copy(color2 = null) } }
                    Label(stringResource(R.string.look_direction))
                    Chips(listOf(270 to "↑", 315 to "↗", 0 to "→", 45 to "↘", 90 to "↓", 135 to "↙", 180 to "←", 225 to "↖"), b.angle) { a -> setB { it.copy(angle = a) } }
                }
            }
            "aurora" -> Hint(stringResource(R.string.look_aurora_hint))
            "pattern" -> {
                Chips(listOf("dots" to stringResource(R.string.look_pattern_dots), "grid" to stringResource(R.string.look_pattern_grid), "diagonal" to stringResource(R.string.look_pattern_diagonal), "sheep" to stringResource(R.string.look_pattern_sheep), "waves" to stringResource(R.string.look_pattern_waves), "plus" to stringResource(R.string.look_pattern_plus)), b.pattern) { p -> setB { it.copy(pattern = p) } }
                ColorRow(stringResource(R.string.look_pattern_color), parseColor(b.color2) ?: Palette.accent, b.color2 != null,
                    { pick((b.color2 ?: Palette.accent.hex()) to { c -> setB { it.copy(color2 = c) } }) }) { setB { it.copy(color2 = null) } }
                SliderRow(stringResource(R.string.look_intensity), b.patternAlpha, 0.03f..0.35f, pct(b.patternAlpha / 0.35f)) { v -> setB { it.copy(patternAlpha = v) } }
                SliderRow(stringResource(R.string.look_size), b.patternSize, 0.5f..2.2f, "${(b.patternSize * 100).roundToInt()}%") { v -> setB { it.copy(patternSize = v) } }
            }
            "image" -> {
                OutlinedButton(onClick = pickPhoto) { Icon(Icons.Filled.Image, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.look_change_photo)) }
                SliderRow(stringResource(R.string.look_dim), b.dim, 0f..0.95f, pct(b.dim)) { v -> setB { it.copy(dim = v) } }
                Label(stringResource(R.string.look_blur))
                Chips(listOf(0 to stringResource(R.string.look_blur_none), 1 to stringResource(R.string.look_blur_light), 2 to stringResource(R.string.look_blur_medium), 3 to stringResource(R.string.look_blur_strong)), b.blur) { v -> setB { it.copy(blur = v) } }
            }
        }
        SliderRow(stringResource(R.string.look_panel_opacity), look.panels, 0.35f..1f, pct(look.panels)) { v -> Looks.update { it.copy(panels = v) } }
    }

    Section(stringResource(R.string.look_section_terminal)) {
        Label(stringResource(R.string.look_font))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FONTS.forEach { f ->
                val on = f.id == look.font
                val family = remember(f.id) { if (f.asset == null) FontFamily.Monospace else FontFamily(androidx.compose.ui.text.font.Typeface(Looks.typeface(f.id))) }
                Column(
                    Modifier.clip(rounded(10)).background(if (on) Palette.accent.copy(alpha = 0.18f) else Palette.surface2)
                        .border(1.dp, if (on) Palette.accent else Color.Transparent, rounded(10))
                        .clickable { Looks.update { it.copy(font = f.id) } }.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("{ ok } =>", fontFamily = family, fontSize = 16.sp, color = if (on) Palette.accent else Palette.text)
                    Text(f.title(), fontSize = 11.sp, color = Palette.muted)
                }
            }
        }
        var size by remember { mutableIntStateOf(app.settings.fontSize) }
        SliderRow(stringResource(R.string.look_font_size), size.toFloat(), 14f..64f, "$size") { v -> size = v.roundToInt(); app.settings.fontSize = size }
        Label(stringResource(R.string.look_term_colors))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(stringResource(R.string.look_same_as_app), look.termTheme == null) { Looks.update { it.copy(termTheme = null) } }
            THEMES.forEach { t -> Choice(t.title(), look.termTheme == t.id, dots = t) { Looks.update { it.copy(termTheme = t.id) } } }
        }
        SliderRow(stringResource(R.string.look_bg_opacity), look.termOpacity, 0f..1f, pct(look.termOpacity)) { v -> Looks.update { it.copy(termOpacity = v) } }
        Hint(stringResource(R.string.look_bg_opacity_hint))
        Label(stringResource(R.string.look_cursor))
        Chips(listOf(0 to "█ " + stringResource(R.string.look_cursor_block), 1 to "▁ " + stringResource(R.string.look_cursor_underline), 2 to "▏ " + stringResource(R.string.look_cursor_bar)), look.cursor) { c -> Looks.update { it.copy(cursor = c) } }
        SwitchRow(stringResource(R.string.look_cursor_blink), look.cursorBlink) { v -> Looks.update { it.copy(cursorBlink = v) } }
    }

    Section(stringResource(R.string.look_section_interface)) {
        SliderRow(stringResource(R.string.look_roundness), look.roundness, 0f..2f, when { look.roundness < 0.15f -> stringResource(R.string.look_roundness_square); look.roundness > 1.6f -> stringResource(R.string.look_roundness_very); else -> pct(look.roundness / 2f) }) { v -> Looks.update { it.copy(roundness = v) } }
        SliderRow(stringResource(R.string.look_ui_size), look.uiScale, 0.8f..1.3f, pct(look.uiScale)) { v -> Looks.update { it.copy(uiScale = (v * 20).roundToInt() / 20f) } }
        SliderRow(stringResource(R.string.look_text_size), look.textScale, 0.8f..1.4f, pct(look.textScale)) { v -> Looks.update { it.copy(textScale = (v * 20).roundToInt() / 20f) } }
        SliderRow(stringResource(R.string.look_key_height), look.keyHeight.toFloat(), 32f..64f, "${look.keyHeight} dp") { v -> Looks.update { it.copy(keyHeight = v.roundToInt()) } }
        SwitchRow(stringResource(R.string.look_mono_ui), look.monoUi) { v -> Looks.update { it.copy(monoUi = v) } }
        SwitchRow(stringResource(R.string.look_animations), look.animations) { v -> Looks.update { it.copy(animations = v) } }
    }

    Section(stringResource(R.string.look_section_advanced)) {
        Hint(stringResource(R.string.look_advanced_hint))
        UI_ROLES.forEach { (role, name) ->
            val custom = if (role == "accent") look.accent else look.colors[role]
            val shown = when (role) {
                "bg" -> Palette.bg; "surface" -> Palette.surface.copy(alpha = 1f); "text" -> Palette.text; "muted" -> Palette.muted
                "accent" -> Palette.accent; "working" -> Palette.working; "blocked" -> Palette.blocked; "done" -> Palette.done
                else -> Palette.error
            }
            fun set(c: String?) = Looks.update { if (role == "accent") it.copy(accent = c) else it.copy(colors = if (c == null) it.colors - role else it.colors + (role to c)) }
            ColorRow(stringResource(name), shown, custom != null, { pick(shown.hex() to { c -> set(c) }) }) { set(null) }
        }
    }

    Section(stringResource(R.string.look_section_share)) {
        Hint(stringResource(R.string.look_share_hint))
        val clipLabel = stringResource(R.string.look_share_clip_label)
        val copied = stringResource(R.string.look_share_copied)
        val chooser = stringResource(R.string.look_share_chooser)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(clipLabel, Looks.encode()))
                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Filled.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.look_copy)) }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Looks.encode())
                context.startActivity(Intent.createChooser(send, chooser))
            }) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.look_send)) }
            OutlinedButton(onClick = import) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.look_paste_code)) }
            OutlinedButton(onClick = { Looks.set(Appearance()) }) { Icon(Icons.Filled.RestartAlt, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.look_reset_default)) }
        }
    }
    Spacer(Modifier.height(40.dp))
}

private fun pct(v: Float) = "${(v * 100).roundToInt()}%"

// --- preview ---

@Composable
private fun Preview(look: Appearance, compact: Boolean) {
    val tt = theme(look.termTheme ?: look.theme)
    fun ansi(i: Int) = Color(tt.ansi[i])
    val fg = Color(tt.fg)
    Box(Modifier.fillMaxWidth().height(if (compact) 178.dp else 250.dp).clip(rounded(16)).border(1.dp, Palette.line, rounded(16))) {
        AppBackdrop {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clip(rounded(12)).background(Palette.surface).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot("working")
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text("api · claude", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("~/Codes/api", color = Palette.muted, fontSize = 11.sp)
                    }
                    Text(stringResource(R.string.look_status_permission), color = Palette.blocked, fontSize = 11.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.blocked.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp))
                }
                val termBg = if (look.termTheme == null) Palette.bg else Color(tt.bg)
                Column(
                    Modifier.fillMaxWidth().weight(1f).clip(rounded(10)).background(termBg.copy(alpha = look.termOpacity)).padding(10.dp),
                ) {
                    val mono = Palette.monoFont
                    val passed = stringResource(R.string.look_preview_passed)
                    val failed = stringResource(R.string.look_preview_failed)
                    val warning = stringResource(R.string.look_preview_warning)
                    val sheep = stringResource(R.string.look_preview_sheep)
                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(color = ansi(2))) { append("dev") }
                        withStyle(SpanStyle(color = fg)) { append(":") }
                        withStyle(SpanStyle(color = ansi(4))) { append("~/api") }
                        withStyle(SpanStyle(color = fg)) { append(" $ npm test\n") }
                        withStyle(SpanStyle(color = ansi(10))) { append("✓ $passed ") }
                        withStyle(SpanStyle(color = ansi(9))) { append("✗ $failed\n") }
                        withStyle(SpanStyle(color = ansi(3))) { append("⚠ $warning ") }
                        withStyle(SpanStyle(color = ansi(5))) { append("const ") }
                        withStyle(SpanStyle(color = ansi(6))) { append(sheep) }
                        withStyle(SpanStyle(color = fg)) { append(" = 🐑\n$ ") }
                    }, fontFamily = mono, fontSize = 12.sp, lineHeight = 16.sp)
                    val cursorColor = if (look.termTheme == null) Palette.accent else Color(tt.accent)
                    Box(Modifier.offset(x = 14.dp, y = (-14).dp).let {
                        when (look.cursor) { 1 -> it.size(8.dp, 2.dp).offset(y = 12.dp); 2 -> it.size(2.dp, 14.dp); else -> it.size(8.dp, 14.dp) }
                    }.background(cursorColor))
                }
                if (!compact) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Esc", "Tab", "↑", "↓", stringResource(R.string.look_preview_yes)).forEachIndexed { i, k ->
                        Text(k, fontFamily = Mono, fontSize = 12.sp, color = if (i == 4) Palette.blocked else Palette.text,
                            modifier = Modifier.clip(rounded(7)).background(Palette.surface2).padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                }
            }
        }
    }
}

// --- pieces ---

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title.uppercase(), color = Palette.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        content()
    }
}

@Composable private fun Label(t: String) = Text(t, color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
@Composable private fun Hint(t: String) = Text(t, color = Palette.muted, fontSize = 12.sp)

@Composable
private fun ThemeCard(t: ThemeSpec, selected: Boolean, onClick: () -> Unit) {
    val bg = Color(t.bg)
    Column(
        Modifier.width(112.dp).clip(rounded(12)).background(bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) Palette.accent else Color(t.fg).copy(alpha = 0.15f), rounded(12))
            .clickable(onClick = onClick).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.height(32.dp)) {
            Box(Modifier.padding(top = 3.dp).size(10.dp).clip(CircleShape).background(Color(t.accent)))
            Spacer(Modifier.width(6.dp))
            Text(t.title(), color = Color(t.fg), fontSize = 12.sp, lineHeight = 14.sp, maxLines = 2, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf(1, 2, 3, 4, 5, 6).forEach { Box(Modifier.size(11.dp).clip(rounded(3)).background(Color(t.ansi[if (t.dark) it + 8 else it]))) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(14.dp)) {
            Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(50)).background(Color(t.fg).copy(alpha = 0.25f)))
            if (selected) { Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.Check, null, tint = Palette.accent, modifier = Modifier.size(14.dp)) }
        }
    }
}

@Composable
private fun Swatch(c: Color, selected: Boolean, label: String? = null, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(c)
                .border(if (selected) 3.dp else 1.dp, if (selected) Palette.text else Palette.line, CircleShape).clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { if (selected) Icon(Icons.Filled.Check, null, tint = if (c.isLight()) Color.Black else Color.White, modifier = Modifier.size(18.dp)) }
        if (label != null) Text(label, fontSize = 10.sp, color = Palette.muted)
    }
}

@Composable
private fun AddSwatch(onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape)
            .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Add, stringResource(R.string.look_other_color), tint = Color.White) }
}

@Composable
private fun <T> Chips(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) -> Choice(label, v == selected) { onPick(v) } }
    }
}

@Composable
private fun Choice(label: String, on: Boolean, dots: ThemeSpec? = null, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) Palette.accent else Palette.surface2).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dots != null) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(dots.bg)).border(1.dp, Color(dots.ansi[2]), CircleShape))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = if (on) Palette.onAccent else Palette.text, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(shown, color = Palette.muted, fontSize = 13.sp)
        }
        Slider(
            value = value.coerceIn(range), onValueChange = onChange, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = Palette.accent, activeTrackColor = Palette.accent, inactiveTrackColor = Palette.surface3),
        )
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.onAccent))
    }
}

@Composable
private fun ColorRow(label: String, color: Color, custom: Boolean, onPick: () -> Unit, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(rounded(10)).clickable(onClick = onPick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(rounded(8)).background(color).border(1.dp, Palette.line, rounded(8)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp)
            Text(if (custom) color.hex() else stringResource(R.string.look_from_theme), fontSize = 11.sp, color = Palette.muted, fontFamily = Mono)
        }
        if (custom) IconButton(onClick = onClear) { Icon(Icons.Filled.Close, stringResource(R.string.look_reset_to_theme), tint = Palette.muted) }
    }
}

// --- color picker ---

@Composable
fun ColorPickerDialog(initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val start = parseColor(initial) ?: Palette.accent
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(android.graphics.Color.argb(255, (start.red * 255).roundToInt(), (start.green * 255).roundToInt(), (start.blue * 255).roundToInt()), it) } }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    var text by remember { mutableStateOf(start.hex()) }
    fun color() = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))
    fun fromHsv() { text = color().hex() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.look_pick_color)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.fillMaxWidth().height(56.dp).clip(rounded(12)).background(color()).border(1.dp, Palette.line, rounded(12)))
                GradientBar(h / 360f, Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) })) { h = it * 360f; fromHsv() }
                GradientBar(s, Brush.horizontalGradient(listOf(Color(android.graphics.Color.HSVToColor(floatArrayOf(h, 0f, v))), Color(android.graphics.Color.HSVToColor(floatArrayOf(h, 1f, v)))))) { s = it; fromHsv() }
                GradientBar(v, Brush.horizontalGradient(listOf(Color.Black, Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, 1f)))))) { v = it; fromHsv() }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (ACCENTS + listOf("#0E1116", "#1A1B26", "#282A36", "#F6F8FA", "#FFF5FA", "#000000")).forEach { hex ->
                        Box(Modifier.size(26.dp).clip(CircleShape).background(parseColor(hex)!!).border(1.dp, Palette.line, CircleShape).clickable {
                            parseColor(hex)?.let { c ->
                                val out = FloatArray(3)
                                android.graphics.Color.colorToHSV(android.graphics.Color.parseColor(hex), out)
                                h = out[0]; s = out[1]; v = out[2]; text = c.hex()
                            }
                        })
                    }
                }
                OutlinedTextField(
                    text, { t ->
                        text = t
                        parseColor(t)?.let {
                            val out = FloatArray(3)
                            android.graphics.Color.colorToHSV(android.graphics.Color.parseColor("#" + t.trim().removePrefix("#").takeLast(6)), out)
                            h = out[0]; s = out[1]; v = out[2]
                        }
                    },
                    label = { Text("Hex") }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(color().hex()) }) { Text(stringResource(R.string.look_use)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.look_cancel)) } },
    )
}

/** A gradient track with a round thumb; reports 0..1 while dragged or tapped. */
@Composable
private fun GradientBar(value: Float, brush: Brush, onChange: (Float) -> Unit) {
    var width by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    Box(
        Modifier.fillMaxWidth().height(30.dp)
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(width) { detectTapGestures { onChange((it.x / width).coerceIn(0f, 1f)) } }
            .pointerInput(width) { detectDragGestures { change, _ -> onChange((change.position.x / width).coerceIn(0f, 1f)) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(50)).background(brush).border(1.dp, Palette.line, RoundedCornerShape(50)))
        val x = with(density) { (value.coerceIn(0f, 1f) * width).toDp() } - 13.dp
        Box(Modifier.offset { IntOffset(with(density) { x.roundToPx() }, 0) }.size(26.dp).clip(CircleShape).background(Color.White).border(BorderStroke(3.dp, Color(0x66000000)), CircleShape))
    }
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember {
        mutableStateOf(context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.takeIf { it.trim().startsWith("{") } ?: "")
    }
    val parsed = Looks.decode(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.look_paste_theme)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, placeholder = { Text("{\"theme\":…}") }, minLines = 3, maxLines = 6, textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 12.sp))
                Text(
                    when {
                        text.isBlank() -> stringResource(R.string.look_import_empty)
                        parsed == null -> stringResource(R.string.look_import_invalid)
                        else -> stringResource(R.string.look_import_summary, theme(parsed.theme).title(), backdropKinds().toMap()[parsed.backdrop.kind] ?: parsed.backdrop.kind)
                    },
                    color = if (text.isNotBlank() && parsed == null) Palette.error else Palette.muted, fontSize = 12.sp,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = {
                val p = parsed!!
                // A shared theme can't bring the sender's photo: fall back to an aurora if this phone has none.
                Looks.set(if (p.backdrop.kind == "image" && !Looks.imageFile.exists()) p.copy(backdrop = p.backdrop.copy(kind = "aurora")) else p)
                onDismiss()
            }) { Text(stringResource(R.string.look_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.look_cancel)) } },
    )
}

private val BACKDROP_KINDS = listOf(
    "solid" to R.string.look_color, "gradient" to R.string.look_kind_gradient, "aurora" to R.string.look_kind_aurora,
    "pattern" to R.string.look_kind_pattern, "image" to R.string.look_kind_image,
)

@Composable
private fun backdropKinds(): List<Pair<String, String>> = BACKDROP_KINDS.map { (k, res) -> k to stringResource(res) }
