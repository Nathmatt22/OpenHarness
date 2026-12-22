package io.openharness.mobile.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Interface identities, each with a dark and a light palette; CLI is always dark. */
enum class ThemeStyle { HARNESS, CLAUDE, GPT, MATERIAL, CLI }

/** Source colours offered for Material You (same list as the desktop swatches). */
data class MaterialSeed(val id: String, val hex: String)

val MaterialSeeds = listOf(
    MaterialSeed("violet", "#6750a4"),
    MaterialSeed("blue", "#0b57d0"),
    MaterialSeed("teal", "#006a6a"),
    MaterialSeed("green", "#146c2e"),
    MaterialSeed("amber", "#7a5b00"),
    MaterialSeed("orange", "#9a4600"),
    MaterialSeed("red", "#b3261e"),
    MaterialSeed("pink", "#b61f5e")
)

/** Same token system as the desktop CSS. */
data class Tokens(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val line: Color,
    val lineStrong: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val accent: Color,
    val accentSoft: Color,
    val danger: Color,
    val ok: Color,
    /** Text drawn on the accent colour (dark on the mint, white on Claude/GPT). */
    val accentInk: Color = Color(0xFF0D211D),
    val serifTitles: Boolean = false,
    /** CLI identity: monospace type everywhere. */
    val mono: Boolean = false,
    /** Material 3 identity: pill buttons, tonal cards, filled fields. */
    val material: Boolean = false,
    val primaryContainer: Color = Color.Unspecified,
    val onPrimaryContainer: Color = Color.Unspecified,
    val secondaryContainer: Color = Color.Unspecified,
    val onSecondaryContainer: Color = Color.Unspecified
)

val DarkTokens = Tokens(
    bg = Color(0xFF1B1E23),
    surface = Color(0xFF191C20),
    surface2 = Color(0xFF23272D),
    surface3 = Color(0xFF2C3138),
    line = Color(0xFF2A2F35),
    lineStrong = Color(0xFF3A414A),
    text = Color(0xFFF1F4F6),
    text2 = Color(0xFFA8B0B8),
    text3 = Color(0xFF7F8892),
    accent = Color(0xFF4FD8BF),
    accentSoft = Color(0x1F4FD8BF),
    danger = Color(0xFFF2727F),
    ok = Color(0xFF57D98A),
    accentInk = Color(0xFF0D211D)
)

val LightTokens = Tokens(
    bg = Color(0xFFF4F7F6),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFEEF3F1),
    surface3 = Color(0xFFE2EAE7),
    line = Color(0xFFDFE7E4),
    lineStrong = Color(0xFFC8D3CF),
    text = Color(0xFF16211E),
    text2 = Color(0xFF4D5C57),
    text3 = Color(0xFF7D8B86),
    accent = Color(0xFF0F9E86),
    accentSoft = Color(0x140F9E86),
    danger = Color(0xFFC8434F),
    ok = Color(0xFF1F9D6B),
    accentInk = Color(0xFFFFFFFF)
)

/**
 * claude.ai: charcoal and oat, terracotta accent, serif display titles.
 * Palette from the Open UI Claude reference: light paper #F5F5F3 / #FCFCFC
 * cards, #E8E6E2 fills, #C9C9C8 borders, terracotta #D96F4D / #FAE5DA; dark
 * #191919 / #262221 surfaces.
 */
val ClaudeDarkTokens = Tokens(
    bg = Color(0xFF21201E),
    surface = Color(0xFF191919),
    surface2 = Color(0xFF262221),
    surface3 = Color(0xFF302D2A),
    line = Color(0xFF34322F),
    lineStrong = Color(0xFF4A4743),
    text = Color(0xFFF5F4EF),
    text2 = Color(0xFFC2C1BC),
    text3 = Color(0xFF91908A),
    accent = Color(0xFFD97757),
    accentSoft = Color(0x26D97757),
    danger = Color(0xFFE2604C),
    ok = Color(0xFF7FB069),
    accentInk = Color(0xFFFFFFFF),
    serifTitles = true
)

val ClaudeLightTokens = Tokens(
    bg = Color(0xFFF5F5F3),
    surface = Color(0xFFFCFCFC),
    surface2 = Color(0xFFEBEBE9),
    surface3 = Color(0xFFE8E6E2),
    line = Color(0xFFE3E1DD),
    lineStrong = Color(0xFFC9C9C8),
    text = Color(0xFF1F1E1D),
    text2 = Color(0xFF5F5E59),
    text3 = Color(0xFF6B6B6B),
    accent = Color(0xFFC96442),
    accentSoft = Color(0x1FD96F4D),
    danger = Color(0xFFB4483A),
    ok = Color(0xFF3F7D4E),
    accentInk = Color(0xFFFFFFFF),
    serifTitles = true
)

/**
 * ChatGPT: near-black neutrals and the signature green. Palette from the
 * Open UI ChatGPT reference: #000000 canvas, #1F2125 surfaces, #FDFDFD light
 * canvas, #FCFCFE cards, #F3F4F7 fills, #6E757A secondary text.
 */
val GptDarkTokens = Tokens(
    bg = Color(0xFF000000),
    surface = Color(0xFF1F2125),
    surface2 = Color(0xFF282B30),
    surface3 = Color(0xFF33373D),
    line = Color(0xFF2C2F34),
    lineStrong = Color(0xFF454A52),
    text = Color(0xFFFDFDFD),
    text2 = Color(0xFFB8BCC2),
    text3 = Color(0xFF8A8F96),
    accent = Color(0xFF10A37F),
    accentSoft = Color(0x2610A37F),
    danger = Color(0xFFEF4146),
    ok = Color(0xFF19C37D),
    accentInk = Color(0xFFFFFFFF)
)

val GptLightTokens = Tokens(
    bg = Color(0xFFFDFDFD),
    surface = Color(0xFFFCFCFE),
    surface2 = Color(0xFFF3F4F7),
    surface3 = Color(0xFFE9E9EC),
    line = Color(0xFFE5E5E5),
    lineStrong = Color(0xFFC9CACD),
    text = Color(0xFF000000),
    text2 = Color(0xFF5D5D5D),
    text3 = Color(0xFF6E757A),
    accent = Color(0xFF0E8A6C),
    accentSoft = Color(0x1F0E8A6C),
    danger = Color(0xFFD93A3F),
    ok = Color(0xFF0F8A5F),
    accentInk = Color(0xFFFFFFFF)
)

/** CLI identity: a monochrome text terminal — monospace type, light text on neutral near-black. */
val CliTokens = Tokens(
    bg = Color(0xFF0A0A0A),
    surface = Color(0xFF111111),
    surface2 = Color(0xFF181818),
    surface3 = Color(0xFF222222),
    line = Color(0xFF3A3A3A),
    lineStrong = Color(0xFF5C5C5C),
    text = Color(0xFFE8E8E8),
    text2 = Color(0xFFB4B4B4),
    text3 = Color(0xFF8A8A8A),
    accent = Color(0xFFF2F2F2),
    accentSoft = Color(0x1CFFFFFF),
    danger = Color(0xFFF2F2F2),
    ok = Color(0xFFE8E8E8),
    accentInk = Color(0xFF0A0A0A),
    mono = true
)

/** Material 3 baseline palette, used when Android 12+ dynamic colours are absent. */
val MaterialLightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF6750A4), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEADDFF), onPrimaryContainer = Color(0xFF21005D),
    secondary = Color(0xFF625B71), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8DEF8), onSecondaryContainer = Color(0xFF1D192B),
    tertiary = Color(0xFF7D5260), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD8E4), onTertiaryContainer = Color(0xFF31111D),
    background = Color(0xFFFEF7FF), onBackground = Color(0xFF1D1B20),
    surface = Color(0xFFFEF7FF), onSurface = Color(0xFF1D1B20),
    surfaceVariant = Color(0xFFE7E0EC), onSurfaceVariant = Color(0xFF49454F),
    outline = Color(0xFF79747E), outlineVariant = Color(0xFFCAC4D0),
    error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF322F35), inverseOnSurface = Color(0xFFF5EFF7),
    inversePrimary = Color(0xFFD0BCFF), scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFEF7FF), surfaceDim = Color(0xFFDED8E1),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF7F2FA),
    surfaceContainer = Color(0xFFF3EDF7), surfaceContainerHigh = Color(0xFFECE6F0),
    surfaceContainerHighest = Color(0xFFE6E0E9)
)

val MaterialDarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFD0BCFF), onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B), onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCCC2DC), onSecondary = Color(0xFF332D41),
    secondaryContainer = Color(0xFF4A4458), onSecondaryContainer = Color(0xFFE8DEF8),
    tertiary = Color(0xFFEFB8C8), onTertiary = Color(0xFF492532),
    tertiaryContainer = Color(0xFF633B48), onTertiaryContainer = Color(0xFFFFD8E4),
    background = Color(0xFF141218), onBackground = Color(0xFFE6E1E5),
    surface = Color(0xFF141218), onSurface = Color(0xFFE6E1E5),
    surfaceVariant = Color(0xFF49454F), onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF938F99), outlineVariant = Color(0xFF49454F),
    error = Color(0xFFF2B8B5), onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18), onErrorContainer = Color(0xFFF9DEDC),
    inverseSurface = Color(0xFFE6E1E5), inverseOnSurface = Color(0xFF313033),
    inversePrimary = Color(0xFF6750A4), scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3B383E), surfaceDim = Color(0xFF141218),
    surfaceContainerLowest = Color(0xFF0F0D13), surfaceContainerLow = Color(0xFF1D1B20),
    surfaceContainer = Color(0xFF211F26), surfaceContainerHigh = Color(0xFF2B2930),
    surfaceContainerHighest = Color(0xFF36343B)
)

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/** CLI identity: square corners everywhere. */
private val CliShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp)
)

/** Rounded shape for the active tokens; the CLI identity forces square corners (radius 0). */
fun Tokens.shape(radius: Dp): Shape = if (mono) RectangleShape else RoundedCornerShape(radius)

/** Circle for the active tokens; square on the CLI identity. */
val Tokens.circleShape: Shape get() = if (mono) RectangleShape else CircleShape

/** CLI identity: monospace family on every Material 3 text style. */
private val MonoTypography: Typography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.copy(fontFamily = FontFamily.Monospace),
        displayMedium = t.displayMedium.copy(fontFamily = FontFamily.Monospace),
        displaySmall = t.displaySmall.copy(fontFamily = FontFamily.Monospace),
        headlineLarge = t.headlineLarge.copy(fontFamily = FontFamily.Monospace),
        headlineMedium = t.headlineMedium.copy(fontFamily = FontFamily.Monospace),
        headlineSmall = t.headlineSmall.copy(fontFamily = FontFamily.Monospace),
        titleLarge = t.titleLarge.copy(fontFamily = FontFamily.Monospace),
        titleMedium = t.titleMedium.copy(fontFamily = FontFamily.Monospace),
        titleSmall = t.titleSmall.copy(fontFamily = FontFamily.Monospace),
        bodyLarge = t.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        bodyMedium = t.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        bodySmall = t.bodySmall.copy(fontFamily = FontFamily.Monospace),
        labelLarge = t.labelLarge.copy(fontFamily = FontFamily.Monospace),
        labelMedium = t.labelMedium.copy(fontFamily = FontFamily.Monospace),
        labelSmall = t.labelSmall.copy(fontFamily = FontFamily.Monospace)
    )
}

/** Typeface for a token set: monospace on CLI, serif for Claude titles, default otherwise. */
fun fontFamilyFor(tokens: Tokens): FontFamily = when {
    tokens.mono -> FontFamily.Monospace
    tokens.serifTitles -> FontFamily.Serif
    else -> FontFamily.Default
}

/** Maps a Material 3 colour scheme (dynamic or baseline) onto the app tokens. */
fun tokensFromScheme(scheme: ColorScheme): Tokens = Tokens(
    bg = scheme.background,
    surface = scheme.surfaceContainer,
    surface2 = scheme.surfaceContainerHigh,
    surface3 = scheme.surfaceContainerHighest,
    line = scheme.outlineVariant,
    lineStrong = scheme.outline,
    text = scheme.onSurface,
    text2 = scheme.onSurfaceVariant,
    text3 = scheme.outline,
    accent = scheme.primary,
    accentSoft = scheme.primary.copy(alpha = 0.12f),
    danger = scheme.error,
    ok = if (scheme.background.luminance() > 0.5f) Color(0xFF146C2E) else Color(0xFF6DD58C),
    accentInk = scheme.onPrimary,
    serifTitles = false,
    material = true,
    primaryContainer = scheme.primaryContainer,
    onPrimaryContainer = scheme.onPrimaryContainer,
    secondaryContainer = scheme.secondaryContainer,
    onSecondaryContainer = scheme.onSecondaryContainer
)

private fun applyAmoled(base: Tokens, light: Boolean): Tokens = if (light) base.copy(
    bg = Color(0xFFFFFFFF), surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF3F5F4), surface3 = Color(0xFFE6E9E8),
    line = Color(0xFFD8DEDB), lineStrong = Color(0xFFB7C1BC)
) else base.copy(
    bg = Color(0xFF000000), surface = Color(0xFF07090A),
    surface2 = Color(0xFF101315), surface3 = Color(0xFF181C1F),
    line = Color(0xFF1F2429), lineStrong = Color(0xFF333A40)
)

/**
 * AMOLED switch, same rule as the desktop CSS: absolute black on every dark
 * palette, absolute white on every light one, whatever the interface identity.
 */
fun tokensFor(style: ThemeStyle, light: Boolean, amoled: Boolean = false): Tokens {
    val base = when (style) {
        ThemeStyle.HARNESS -> if (light) LightTokens else DarkTokens
        ThemeStyle.CLAUDE -> if (light) ClaudeLightTokens else ClaudeDarkTokens
        ThemeStyle.GPT -> if (light) GptLightTokens else GptDarkTokens
        ThemeStyle.MATERIAL -> tokensFromScheme(if (light) MaterialLightScheme else MaterialDarkScheme)
        ThemeStyle.CLI -> CliTokens
    }
    if (!amoled) return base
    return applyAmoled(base, light)
}

private fun schemeForTokens(tokens: Tokens, light: Boolean): ColorScheme {
    val base = if (light) lightColorScheme() else darkColorScheme()
    return base.copy(
        primary = tokens.accent, onPrimary = tokens.accentInk,
        primaryContainer = tokens.accentSoft, onPrimaryContainer = tokens.accent,
        secondary = tokens.text2, onSecondary = tokens.surface,
        secondaryContainer = tokens.surface2, onSecondaryContainer = tokens.text,
        background = tokens.bg, onBackground = tokens.text,
        surface = tokens.surface, onSurface = tokens.text,
        surfaceContainer = tokens.surface, surfaceContainerHigh = tokens.surface2,
        surfaceContainerHighest = tokens.surface3,
        surfaceVariant = tokens.surface2, onSurfaceVariant = tokens.text2,
        outline = tokens.lineStrong, outlineVariant = tokens.line,
        error = tokens.danger, onError = Color.White, errorContainer = tokens.surface2,
        onErrorContainer = tokens.danger, scrim = Color.Black
    )
}

/** Hex `#rrggbb` (or `#rgb`) to Color, or null when the text is not a colour. */
fun parseHexColor(value: String?): Color? {
    val raw = value?.trim()?.removePrefix("#") ?: return null
    val full = when (raw.length) {
        3 -> raw.map { "$it$it" }.joinToString("")
        6 -> raw
        else -> return null
    }
    if (!full.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return Color(0xFF000000L or full.toLong(16))
}

private data class Oklch(val l: Double, val c: Double, val h: Double)

private fun clamp01(v: Double) = v.coerceIn(0.0, 1.0)
private fun srgbToLinear(c: Double) = if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
private fun linearToSrgb(c: Double) = if (c <= 0.0031308) 12.92 * c else 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055

private fun colorToOklch(color: Color): Oklch {
    val r = srgbToLinear(color.red.toDouble())
    val g = srgbToLinear(color.green.toDouble())
    val b = srgbToLinear(color.blue.toDouble())
    val l_ = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m_ = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s_ = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    val l = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_
    val a = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_
    val bb = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_
    return Oklch(l, Math.hypot(a, bb), Math.toDegrees(Math.atan2(bb, a)))
}

private fun oklchColor(l: Double, c: Double, hue: Double): Color {
    val rad = Math.toRadians(hue)
    val a = c * Math.cos(rad)
    val b = c * Math.sin(rad)
    val l_ = l + 0.3963377774 * a + 0.2158037573 * b
    val m_ = l - 0.1055613458 * a - 0.0638541728 * b
    val s_ = l - 0.0894841775 * a - 1.2914855480 * b
    val ll = l_ * l_ * l_
    val mm = m_ * m_ * m_
    val ss = s_ * s_ * s_
    val r = linearToSrgb(clamp01(4.0767416621 * ll - 3.3077115913 * mm + 0.2309699292 * ss))
    val g = linearToSrgb(clamp01(-1.2684380046 * ll + 2.6097574011 * mm - 0.3413193965 * ss))
    val bl = linearToSrgb(clamp01(-0.0041960863 * ll - 0.7034186147 * mm + 1.7076147010 * ss))
    return Color(r.toFloat(), g.toFloat(), bl.toFloat())
}

/** Same OKLCH recipe as the desktop `src/ui/material-color.ts`: seed colour to M3 roles. */
fun materialSchemeFromSeed(seed: Color, light: Boolean): ColorScheme {
    val s = colorToOklch(seed)
    val h = if (s.c > 0.004) s.h else 0.0
    val pC = if (s.c < 0.015) 0.03 else (s.c * 1.1).coerceIn(0.07, 0.16)
    val nC = (s.c * 0.12).coerceIn(0.004, 0.022)
    val nvC = (s.c * 0.22).coerceIn(0.008, 0.04)
    val th = (h + 60.0) % 360.0
    fun tone(l: Double, c: Double, hue: Double = h) = oklchColor(l, c, hue)

    val base = if (light) lightColorScheme() else darkColorScheme()
    return if (light) base.copy(
        primary = tone(0.48, pC), onPrimary = tone(0.99, 0.01),
        primaryContainer = tone(0.90, 0.055), onPrimaryContainer = tone(0.30, 0.13),
        secondary = tone(0.48, maxOf(pC * 0.35, 0.03)), onSecondary = tone(0.99, 0.01),
        secondaryContainer = tone(0.90, 0.045), onSecondaryContainer = tone(0.30, 0.05),
        tertiary = tone(0.48, pC * 0.8, th), onTertiary = tone(0.99, 0.01, th),
        tertiaryContainer = tone(0.89, 0.055, th), onTertiaryContainer = tone(0.30, 0.12, th),
        background = tone(0.985, nC), onBackground = tone(0.25, 0.02),
        surface = tone(0.955, nC), onSurface = tone(0.25, 0.02),
        surfaceVariant = tone(0.925, nC), onSurfaceVariant = tone(0.42, 0.025),
        outline = tone(0.58, nvC), outlineVariant = tone(0.84, nvC),
        surfaceContainerLowest = tone(0.99, nC), surfaceContainerLow = tone(0.97, nC),
        surfaceContainer = tone(0.955, nC), surfaceContainerHigh = tone(0.925, nC),
        surfaceContainerHighest = tone(0.895, nC)
    ) else base.copy(
        primary = tone(0.82, pC), onPrimary = tone(0.30, 0.11),
        primaryContainer = tone(0.42, 0.11), onPrimaryContainer = tone(0.90, 0.055),
        secondary = tone(0.80, maxOf(pC * 0.35, 0.03)), onSecondary = tone(0.25, 0.03),
        secondaryContainer = tone(0.38, 0.045), onSecondaryContainer = tone(0.90, 0.04),
        tertiary = tone(0.82, pC * 0.8, th), onTertiary = tone(0.30, 0.10, th),
        tertiaryContainer = tone(0.42, 0.08, th), onTertiaryContainer = tone(0.90, 0.05, th),
        background = tone(0.17, nC), onBackground = tone(0.92, 0.015),
        surface = tone(0.22, nC), onSurface = tone(0.92, 0.015),
        surfaceVariant = tone(0.27, nC), onSurfaceVariant = tone(0.80, 0.02),
        outline = tone(0.68, nvC), outlineVariant = tone(0.42, nvC),
        surfaceContainerLowest = tone(0.14, nC), surfaceContainerLow = tone(0.195, nC),
        surfaceContainer = tone(0.22, nC), surfaceContainerHigh = tone(0.27, nC),
        surfaceContainerHighest = tone(0.32, nC)
    )
}

val LocalTokens = androidx.compose.runtime.staticCompositionLocalOf { DarkTokens }

@Composable
fun HarnessTheme(
    light: Boolean = isSystemInDarkTheme().not(),
    style: ThemeStyle = ThemeStyle.HARNESS,
    amoled: Boolean = false,
    materialColor: String? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val scheme = when {
        style == ThemeStyle.MATERIAL -> {
            val seed = parseHexColor(materialColor)
            val base = when {
                seed != null -> materialSchemeFromSeed(seed, light)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    if (light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
                else -> if (light) MaterialLightScheme else MaterialDarkScheme
            }
            if (!amoled) base
            else if (light) base.copy(
                background = Color.White, surface = Color.White,
                surfaceContainer = Color(0xFFF7F2FA), surfaceContainerHigh = Color(0xFFF3EDF7),
                surfaceContainerHighest = Color(0xFFECE6F0)
            ) else base.copy(
                background = Color.Black, surface = Color.Black,
                surfaceContainer = Color(0xFF0E0D12), surfaceContainerHigh = Color(0xFF15141A),
                surfaceContainerHighest = Color(0xFF1C1A21)
            )
        }
        else -> schemeForTokens(tokensFor(style, light, amoled), light && style != ThemeStyle.CLI)
    }
    val tokens = when {
        style == ThemeStyle.MATERIAL -> tokensFromScheme(scheme)
        else -> tokensFor(style, light, amoled)
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = if (tokens.mono) MonoTypography else Typography(),
        shapes = if (tokens.mono) CliShapes else MaterialShapes
    ) {
        CompositionLocalProvider(LocalTokens provides tokens) {
            content()
        }
    }
}
