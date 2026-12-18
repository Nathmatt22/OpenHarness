package io.openharness.mobile.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Interface identities, each with a dark and a light palette. */
enum class ThemeStyle { HARNESS, CLAUDE, GPT, MATERIAL }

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

/** claude.ai: charcoal and oat, terracotta accent, serif display titles. */
val ClaudeDarkTokens = Tokens(
    bg = Color(0xFF262624),
    surface = Color(0xFF30302E),
    surface2 = Color(0xFF3A3A36),
    surface3 = Color(0xFF45453F),
    line = Color(0xFF3E3E3A),
    lineStrong = Color(0xFF57574F),
    text = Color(0xFFF0EEE6),
    text2 = Color(0xFFB9B5AB),
    text3 = Color(0xFF8C887E),
    accent = Color(0xFFD97757),
    accentSoft = Color(0x26D97757),
    danger = Color(0xFFE57366),
    ok = Color(0xFF7FB069),
    accentInk = Color(0xFFFFFFFF),
    serifTitles = true
)

val ClaudeLightTokens = Tokens(
    bg = Color(0xFFFAF9F5),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF0EEE6),
    surface3 = Color(0xFFE9E5DA),
    line = Color(0xFFE4E0D4),
    lineStrong = Color(0xFFCFCABA),
    text = Color(0xFF1F1E1D),
    text2 = Color(0xFF5C5A55),
    text3 = Color(0xFF8F8B82),
    accent = Color(0xFFC96442),
    accentSoft = Color(0x1FC96442),
    danger = Color(0xFFBF4B43),
    ok = Color(0xFF3F7D4E),
    accentInk = Color(0xFFFFFFFF),
    serifTitles = true
)

/** ChatGPT: near-black neutrals and the signature green. */
val GptDarkTokens = Tokens(
    bg = Color(0xFF212121),
    surface = Color(0xFF171717),
    surface2 = Color(0xFF2F2F2F),
    surface3 = Color(0xFF3A3A3A),
    line = Color(0xFF333333),
    lineStrong = Color(0xFF4A4A4A),
    text = Color(0xFFECECEC),
    text2 = Color(0xFFB4B4B4),
    text3 = Color(0xFF8E8E8E),
    accent = Color(0xFF10A37F),
    accentSoft = Color(0x2610A37F),
    danger = Color(0xFFEF4146),
    ok = Color(0xFF19C37D),
    accentInk = Color(0xFFFFFFFF)
)

val GptLightTokens = Tokens(
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFF9F9F9),
    surface2 = Color(0xFFF4F4F4),
    surface3 = Color(0xFFECECEC),
    line = Color(0xFFE5E5E5),
    lineStrong = Color(0xFFD4D4D4),
    text = Color(0xFF0D0D0D),
    text2 = Color(0xFF5D5D5D),
    text3 = Color(0xFF8F8F8F),
    accent = Color(0xFF0E8A6C),
    accentSoft = Color(0x1F0E8A6C),
    danger = Color(0xFFD93A3F),
    ok = Color(0xFF0F8A5F),
    accentInk = Color(0xFFFFFFFF)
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

val LocalTokens = androidx.compose.runtime.staticCompositionLocalOf { DarkTokens }

@Composable
fun HarnessTheme(
    light: Boolean = isSystemInDarkTheme().not(),
    style: ThemeStyle = ThemeStyle.HARNESS,
    amoled: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val scheme = when {
        style == ThemeStyle.MATERIAL -> {
            val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
            } else {
                if (light) MaterialLightScheme else MaterialDarkScheme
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
        else -> schemeForTokens(tokensFor(style, light, amoled), light)
    }
    val tokens = when {
        style == ThemeStyle.MATERIAL -> tokensFromScheme(scheme)
        else -> tokensFor(style, light, amoled)
    }
    MaterialTheme(colorScheme = scheme, typography = Typography(), shapes = MaterialShapes) {
        CompositionLocalProvider(LocalTokens provides tokens) {
            content()
        }
    }
}
