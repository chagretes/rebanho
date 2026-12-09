package app.rebanho.ui

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface as ComposeTypeface
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Properties
import app.rebanho.L10n
import app.rebanho.R

/** Everything the person can change about how the app looks. Colors are "#RRGGBB" so a theme can be shared as text. */
@Serializable
data class Appearance(
    val theme: String = "rebanho",
    /** Overrides the theme's accent. */
    val accent: String? = null,
    /** Overrides single UI colors of the theme: bg, surface, text, muted, blocked, error, working, done. */
    val colors: Map<String, String> = emptyMap(),
    val backdrop: Backdrop = Backdrop(),
    /** How opaque cards and bars are over the background (1 = solid). */
    val panels: Float = 1f,
    /** Terminal: its own color theme (null follows the app's), how opaque its background is, font, cursor. */
    val termTheme: String? = null,
    val termOpacity: Float = 1f,
    val font: String = "system",
    val monoUi: Boolean = false,
    val cursor: Int = 0,
    val cursorBlink: Boolean = false,
    /** Corner roundness, 0 (square) to 2 (very round). */
    val roundness: Float = 1f,
    val uiScale: Float = 1f,
    val textScale: Float = 1f,
    val keyHeight: Int = 44,
    val animations: Boolean = true,
)

@Serializable
data class Backdrop(
    /** solid, gradient, aurora, pattern, image */
    val kind: String = "solid",
    val color: String? = null,
    val color2: String? = null,
    val angle: Int = 135,
    /** dots, grid, diagonal, sheep, waves, plus */
    val pattern: String = "dots",
    val patternAlpha: Float = 0.10f,
    val patternSize: Float = 1f,
    /** Image backdrop: how dark the veil over it is, and blur 0..3. The image itself lives in app storage. */
    val dim: Float = 0.55f,
    val blur: Int = 0,
)

/**
 * A color theme: the terminal's 16 colors plus what the app needs on top.
 * Proper names (Dracula, Nord…) are given as [fixedName]; the app's own themes give [nameRes] so they follow the language.
 */
class ThemeSpec(
    val id: String,
    private val fixedName: String,
    val dark: Boolean,
    val bg: Long,
    val fg: Long,
    val accent: Long,
    val warn: Long,
    val ansi: LongArray,
    /** Exact UI colors for themes that want them (else derived from bg/fg). */
    val ui: Map<String, Long> = emptyMap(),
    @StringRes val nameRes: Int = 0,
) {
    /** Display name in the current language. */
    val name: String get() = if (nameRes != 0) L10n.str(nameRes) else fixedName
}

/** Display name in the current language, read from Compose resources. */
@Composable
fun ThemeSpec.title(): String = if (nameRes != 0) stringResource(nameRes) else name

private fun ansi(vararg c: Long) = c.also { require(it.size == 16) }

val THEMES: List<ThemeSpec> = listOf(
    ThemeSpec("rebanho", "", true, 0xFF0E1116, 0xFFE6EDF3, 0xFF7FD48B, 0xFFF0883E,
        ansi(0xFF484F58, 0xFFFF7B72, 0xFF7FD48B, 0xFFD29922, 0xFF58A6FF, 0xFFBC8CFF, 0xFF39C5CF, 0xFFB1BAC4,
            0xFF6E7681, 0xFFFFA198, 0xFFA5E8AE, 0xFFE3B341, 0xFF79C0FF, 0xFFD2A8FF, 0xFF56D4DD, 0xFFF0F6FC),
        ui = mapOf("surface" to 0xFF161B22, "surface2" to 0xFF1F2630, "surface3" to 0xFF2A3340, "line" to 0xFF30363D,
            "muted" to 0xFF8B949E, "error" to 0xFFF85149, "working" to 0xFF58A6FF, "done" to 0xFF7FD48B, "idle" to 0xFF6E7681), nameRes = R.string.look_theme_night),
    ThemeSpec("dia", "", false, 0xFFF6F8FA, 0xFF1F2328, 0xFF1A7F37, 0xFFBC4C00,
        ansi(0xFF24292F, 0xFFCF222E, 0xFF1A7F37, 0xFF9A6700, 0xFF0969DA, 0xFF8250DF, 0xFF1B7C83, 0xFF6E7781,
            0xFF57606A, 0xFFA40E26, 0xFF2DA44E, 0xFFBF8700, 0xFF218BFF, 0xFFA475F9, 0xFF3192AA, 0xFF8C959F),
        ui = mapOf("surface" to 0xFFFFFFFF, "surface2" to 0xFFEFF2F5, "surface3" to 0xFFE2E7EC, "line" to 0xFFD0D7DE), nameRes = R.string.look_theme_day),
    ThemeSpec("meia-noite", "", true, 0xFF000000, 0xFFE6EDF3, 0xFF7FD48B, 0xFFF0883E,
        ansi(0xFF3A3F46, 0xFFFF7B72, 0xFF7FD48B, 0xFFD29922, 0xFF58A6FF, 0xFFBC8CFF, 0xFF39C5CF, 0xFFB1BAC4,
            0xFF6E7681, 0xFFFFA198, 0xFFA5E8AE, 0xFFE3B341, 0xFF79C0FF, 0xFFD2A8FF, 0xFF56D4DD, 0xFFF0F6FC),
        ui = mapOf("surface" to 0xFF0B0D10, "surface2" to 0xFF14171C, "surface3" to 0xFF1E232A, "line" to 0xFF22272E), nameRes = R.string.look_theme_midnight),
    ThemeSpec("pasto", "", true, 0xFF12180F, 0xFFE4EAD8, 0xFFB5D96B, 0xFFE8A04C,
        ansi(0xFF2A3324, 0xFFE2725B, 0xFF9BC46A, 0xFFE0B85A, 0xFF6FA8DC, 0xFFC38FD0, 0xFF6CC4A4, 0xFFC9D1BC,
            0xFF4A5642, 0xFFF0927E, 0xFFB5D96B, 0xFFF2CC6E, 0xFF8EC0EA, 0xFFD6A9E0, 0xFF8ED8BA, 0xFFF1F5E8), nameRes = R.string.look_theme_pasture),
    ThemeSpec("algodao", "", false, 0xFFFFF5FA, 0xFF3D2A3A, 0xFFE0569B, 0xFFD9772B,
        ansi(0xFF3D2A3A, 0xFFD7385E, 0xFF3A9A5B, 0xFFB07D10, 0xFF3F72C4, 0xFFA64DB0, 0xFF1E8C8C, 0xFF8C7A88,
            0xFF6B5768, 0xFFE85A7C, 0xFF4FB26F, 0xFFC9961E, 0xFF5A8BD8, 0xFFBD6AC6, 0xFF2FA3A3, 0xFFB2A2AF),
        ui = mapOf("surface" to 0xFFFFFFFF, "surface2" to 0xFFFBE9F2, "surface3" to 0xFFF5DAE8, "line" to 0xFFEFCFE0), nameRes = R.string.look_theme_cotton_candy),
    ThemeSpec("neon", "", true, 0xFF1A1028, 0xFFF2E9FF, 0xFFFF4FD8, 0xFFFF9F43,
        ansi(0xFF2B1D3F, 0xFFFF5C8A, 0xFF50FAC0, 0xFFFFE66D, 0xFF5CC8FF, 0xFFFF4FD8, 0xFF6DF7FF, 0xFFD9CCEF,
            0xFF4A3766, 0xFFFF7FA5, 0xFF7DFFD4, 0xFFFFF09A, 0xFF86D8FF, 0xFFFF7EE3, 0xFF9CFBFF, 0xFFFFFFFF), nameRes = R.string.look_theme_neon),
    ThemeSpec("dracula", "Dracula", true, 0xFF282A36, 0xFFF8F8F2, 0xFFBD93F9, 0xFFFFB86C,
        ansi(0xFF21222C, 0xFFFF5555, 0xFF50FA7B, 0xFFF1FA8C, 0xFFBD93F9, 0xFFFF79C6, 0xFF8BE9FD, 0xFFF8F8F2,
            0xFF6272A4, 0xFFFF6E6E, 0xFF69FF94, 0xFFFFFFA5, 0xFFD6ACFF, 0xFFFF92DF, 0xFFA4FFFF, 0xFFFFFFFF)),
    ThemeSpec("nord", "Nord", true, 0xFF2E3440, 0xFFD8DEE9, 0xFF88C0D0, 0xFFD08770,
        ansi(0xFF3B4252, 0xFFBF616A, 0xFFA3BE8C, 0xFFEBCB8B, 0xFF81A1C1, 0xFFB48EAD, 0xFF88C0D0, 0xFFE5E9F0,
            0xFF4C566A, 0xFFBF616A, 0xFFA3BE8C, 0xFFEBCB8B, 0xFF81A1C1, 0xFFB48EAD, 0xFF8FBCBB, 0xFFECEFF4)),
    ThemeSpec("tokyo", "Tokyo Night", true, 0xFF1A1B26, 0xFFC0CAF5, 0xFF7AA2F7, 0xFFFF9E64,
        ansi(0xFF15161E, 0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68, 0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFFA9B1D6,
            0xFF414868, 0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68, 0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFFC0CAF5)),
    ThemeSpec("mocha", "Catppuccin Mocha", true, 0xFF1E1E2E, 0xFFCDD6F4, 0xFFCBA6F7, 0xFFFAB387,
        ansi(0xFF45475A, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF, 0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFBAC2DE,
            0xFF585B70, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF, 0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFA6ADC8)),
    ThemeSpec("latte", "Catppuccin Latte", false, 0xFFEFF1F5, 0xFF4C4F69, 0xFF8839EF, 0xFFFE640B,
        ansi(0xFF5C5F77, 0xFFD20F39, 0xFF40A02B, 0xFFDF8E1D, 0xFF1E66F5, 0xFFEA76CB, 0xFF179299, 0xFFACB0BE,
            0xFF6C6F85, 0xFFD20F39, 0xFF40A02B, 0xFFDF8E1D, 0xFF1E66F5, 0xFFEA76CB, 0xFF179299, 0xFFBCC0CC)),
    ThemeSpec("gruvbox", "Gruvbox", true, 0xFF282828, 0xFFEBDBB2, 0xFFFABD2F, 0xFFFE8019,
        ansi(0xFF282828, 0xFFCC241D, 0xFF98971A, 0xFFD79921, 0xFF458588, 0xFFB16286, 0xFF689D6A, 0xFFA89984,
            0xFF928374, 0xFFFB4934, 0xFFB8BB26, 0xFFFABD2F, 0xFF83A598, 0xFFD3869B, 0xFF8EC07C, 0xFFEBDBB2)),
    ThemeSpec("onedark", "One Dark", true, 0xFF282C34, 0xFFABB2BF, 0xFF61AFEF, 0xFFD19A66,
        ansi(0xFF282C34, 0xFFE06C75, 0xFF98C379, 0xFFE5C07B, 0xFF61AFEF, 0xFFC678DD, 0xFF56B6C2, 0xFFABB2BF,
            0xFF5C6370, 0xFFE06C75, 0xFF98C379, 0xFFE5C07B, 0xFF61AFEF, 0xFFC678DD, 0xFF56B6C2, 0xFFFFFFFF)),
    ThemeSpec("rose", "Rosé Pine", true, 0xFF191724, 0xFFE0DEF4, 0xFFEBBCBA, 0xFFF6C177,
        ansi(0xFF26233A, 0xFFEB6F92, 0xFF31748F, 0xFFF6C177, 0xFF9CCFD8, 0xFFC4A7E7, 0xFFEBBCBA, 0xFFE0DEF4,
            0xFF6E6A86, 0xFFEB6F92, 0xFF31748F, 0xFFF6C177, 0xFF9CCFD8, 0xFFC4A7E7, 0xFFEBBCBA, 0xFFE0DEF4),
        ui = mapOf("done" to 0xFF9CCFD8, "working" to 0xFFC4A7E7)),
    ThemeSpec("solarized", "", true, 0xFF002B36, 0xFF93A1A1, 0xFF2AA198, 0xFFCB4B16,
        ansi(0xFF073642, 0xFFDC322F, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFFD33682, 0xFF2AA198, 0xFFEEE8D5,
            0xFF586E75, 0xFFCB4B16, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFF6C71C4, 0xFF2AA198, 0xFFFDF6E3), nameRes = R.string.look_theme_solarized_dark),
    ThemeSpec("solarized-claro", "", false, 0xFFFDF6E3, 0xFF586E75, 0xFF268BD2, 0xFFCB4B16,
        ansi(0xFF073642, 0xFFDC322F, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFFD33682, 0xFF2AA198, 0xFF93A1A1,
            0xFF586E75, 0xFFCB4B16, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFF6C71C4, 0xFF2AA198, 0xFF657B83),
        ui = mapOf("surface" to 0xFFEEE8D5, "surface2" to 0xFFE6DFC8, "surface3" to 0xFFDDD5BC, "line" to 0xFFD3CBB2), nameRes = R.string.look_theme_solarized_light),
    ThemeSpec("monokai", "Monokai", true, 0xFF272822, 0xFFF8F8F2, 0xFFA6E22E, 0xFFFD971F,
        ansi(0xFF272822, 0xFFF92672, 0xFFA6E22E, 0xFFF4BF75, 0xFF66D9EF, 0xFFAE81FF, 0xFFA1EFE4, 0xFFF8F8F2,
            0xFF75715E, 0xFFF92672, 0xFFA6E22E, 0xFFF4BF75, 0xFF66D9EF, 0xFFAE81FF, 0xFFA1EFE4, 0xFFF9F8F5)),
)

fun theme(id: String?) = THEMES.find { it.id == id } ?: THEMES[0]

/** The editable UI colors, in the order the editor shows them. */
val UI_ROLES: List<Pair<String, Int>> = listOf(
    "bg" to R.string.look_role_bg, "surface" to R.string.look_role_surface, "text" to R.string.look_role_text,
    "muted" to R.string.look_role_muted, "accent" to R.string.look_role_accent, "working" to R.string.look_role_working,
    "blocked" to R.string.look_role_blocked, "done" to R.string.look_role_done, "error" to R.string.look_role_error,
)

val ACCENTS = listOf(
    "#7FD48B", "#58A6FF", "#BC8CFF", "#FF79C6", "#FF7B72", "#F0883E",
    "#E3B341", "#39C5CF", "#A6E22E", "#EBBCBA", "#FF4FD8", "#FFFFFF",
)

/** A terminal font. Family names stay as they are; [nameRes] localizes generic ones like "System". */
class MonoFont(val id: String, private val fixedName: String, val asset: String?, @StringRes val nameRes: Int = 0) {
    val name: String get() = if (nameRes != 0) L10n.str(nameRes) else fixedName
}

@Composable
fun MonoFont.title(): String = if (nameRes != 0) stringResource(nameRes) else name

val FONTS = listOf(
    MonoFont("system", "", null, R.string.look_font_system),
    MonoFont("jetbrains", "JetBrains Mono", "fonts/jetbrains-mono.ttf"),
    MonoFont("fira", "Fira Code", "fonts/fira-code.ttf"),
    MonoFont("plex", "IBM Plex Mono", "fonts/ibm-plex-mono.ttf"),
    MonoFont("source", "Source Code Pro", "fonts/source-code-pro.ttf"),
    MonoFont("space", "Space Mono", "fonts/space-mono.ttf"),
    MonoFont("victor", "Victor Mono", "fonts/victor-mono.ttf"),
    MonoFont("martian", "Martian Mono", "fonts/martian-mono.ttf"),
)

fun parseColor(s: String?): Color? = runCatching {
    val h = s!!.trim().removePrefix("#")
    val v = h.toLong(16)
    when (h.length) {
        6 -> Color(0xFF000000 or v)
        8 -> Color(v)
        else -> null
    }
}.getOrNull()

fun Color.hex(): String = "#%06X".format(toArgb() and 0xFFFFFF)

/** Perceived lightness: good enough to pick dark or light text on a color. */
fun Color.isLight() = (0.299 * red + 0.587 * green + 0.114 * blue) > 0.6

/** The look in force, applied to [Palette], the terminal colors and fonts. Saved in preferences. */
object Looks {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = false }
    private lateinit var context: Context
    val state = mutableStateOf(Appearance())
    val current get() = state.value

    /** Bumped when the backdrop image changes, so it reloads. */
    val imageVersion = mutableStateOf(0)

    fun init(context: Context) {
        this.context = context.applicationContext
        val saved = prefs().getString("appearance", null)
        val a = saved?.let { decode(it) } ?: Appearance()
        state.value = a
        apply(a)
    }

    private fun prefs() = context.getSharedPreferences("rebanho", Context.MODE_PRIVATE)

    fun set(a: Appearance) {
        state.value = a
        apply(a)
        prefs().edit().putString("appearance", json.encodeToString(Appearance.serializer(), a)).apply()
    }

    fun update(f: (Appearance) -> Appearance) = set(f(current))

    /** Share code: floats rounded to 2 places so the code stays short. */
    fun encode(a: Appearance = current): String {
        fun r(f: Float) = Math.round(f * 100) / 100f
        val b = a.backdrop
        val tidy = a.copy(
            termOpacity = r(a.termOpacity), panels = r(a.panels), roundness = r(a.roundness),
            uiScale = r(a.uiScale), textScale = r(a.textScale),
            backdrop = b.copy(patternAlpha = r(b.patternAlpha), patternSize = r(b.patternSize), dim = r(b.dim)),
        )
        return json.encodeToString(Appearance.serializer(), tidy)
    }
    fun decode(s: String): Appearance? = runCatching { json.decodeFromString(Appearance.serializer(), s.trim()) }.getOrNull()

    val imageFile get() = java.io.File(context.filesDir, "backdrop.jpg")

    private fun apply(a: Appearance) {
        val t = theme(a.theme)
        val bg = Color(t.bg)
        val fg = Color(t.fg)
        fun ui(role: String, derived: () -> Color): Color =
            parseColor(a.colors[role]) ?: t.ui[role]?.let { Color(it) } ?: derived()
        val k = if (t.dark) 1f else 0.8f
        Palette.dark = t.dark
        Palette.bg = ui("bg") { bg }
        val base = Palette.bg
        Palette.text = ui("text") { fg }
        val panel = ui("surface") { lerp(base, fg, 0.05f * k) }
        Palette.surface = panel.copy(alpha = a.panels)
        Palette.surface2 = ui("surface2") { lerp(panel, fg, 0.05f * k) }.copy(alpha = a.panels)
        Palette.surface3 = ui("surface3") { lerp(panel, fg, 0.10f * k) }.copy(alpha = a.panels)
        Palette.line = ui("line") { lerp(base, fg, 0.16f * k) }
        Palette.muted = ui("muted") { lerp(base, Palette.text, 0.6f) }
        Palette.idle = ui("idle") { lerp(base, Palette.text, 0.45f) }
        Palette.accent = parseColor(a.accent) ?: parseColor(a.colors["accent"]) ?: Color(t.accent)
        Palette.onAccent = if (Palette.accent.isLight()) Color(0xFF0E1116) else Color.White
        Palette.blocked = ui("blocked") { Color(t.warn) }
        Palette.error = ui("error") { Color(if (t.dark) t.ansi[9] else t.ansi[1]) }
        Palette.working = ui("working") { Color(if (t.dark) t.ansi[12] else t.ansi[4]) }
        Palette.done = ui("done") { Color(if (t.dark) t.ansi[10] else t.ansi[2]) }
        Palette.roundness = a.roundness
        Palette.animations = a.animations
        Palette.panels = a.panels
        Palette.uiFont = if (a.monoUi) composeFont(a.font) else FontFamily.Default
        Palette.monoFont = composeFont(a.font)

        // The terminal: its theme (the app's by default), with the app's background when they match.
        val tt = theme(a.termTheme ?: a.theme)
        val termBg = if (a.termTheme == null) Palette.bg else Color(tt.bg)
        Palette.termBg = termBg
        val props = Properties()
        props["foreground"] = Color(tt.fg).hex()
        props["background"] = termBg.hex()
        props["cursor"] = (if (a.termTheme == null) Palette.accent else Color(tt.accent)).hex()
        tt.ansi.forEachIndexed { i, c -> props["color$i"] = Color(c).hex() }
        com.termux.terminal.TerminalColors.COLOR_SCHEME.updateWith(props)
    }

    private val typefaces = HashMap<String, Typeface>()

    /** The terminal's typeface (variable fonts at their regular weight). */
    fun typeface(id: String = current.font): Typeface = typefaces.getOrPut(id) {
        val f = FONTS.find { it.id == id }?.asset ?: return@getOrPut Typeface.MONOSPACE
        runCatching {
            Typeface.Builder(context.assets, f).setFontVariationSettings("'wght' 400").build()
        }.getOrDefault(Typeface.MONOSPACE)
    }

    private fun composeFont(id: String): FontFamily =
        if (id == "system") FontFamily.Monospace else FontFamily(ComposeTypeface(typeface(id)))

    /** A random, coherent look: for the "surprise me" button. */
    fun surprise(): Appearance {
        val r = kotlin.random.Random
        val t = THEMES.random()
        val kinds = listOf("solid", "gradient", "aurora", "aurora", "pattern", "pattern")
        val kind = kinds.random()
        return current.copy(
            theme = t.id,
            accent = if (r.nextBoolean()) null else ACCENTS.random(),
            colors = emptyMap(),
            termTheme = null,
            backdrop = Backdrop(
                kind = kind,
                angle = listOf(0, 45, 90, 135, 180, 225, 270, 315).random(),
                pattern = listOf("dots", "grid", "diagonal", "sheep", "waves", "plus").random(),
                patternAlpha = 0.06f + r.nextFloat() * 0.1f,
                patternSize = 0.7f + r.nextFloat() * 0.8f,
            ),
            panels = if (kind == "solid") 1f else 0.82f,
            termOpacity = if (kind == "solid") 1f else 0.9f,
            font = FONTS.random().id,
            roundness = listOf(0.3f, 1f, 1f, 1.5f).random(),
        )
    }
}
