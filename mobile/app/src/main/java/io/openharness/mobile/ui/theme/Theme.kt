package io.openharness.mobile.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/** Interface identities, each with a dark and a light palette. */
enum class ThemeStyle { HARNESS, CLAUDE, GPT }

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
    val serifTitles: Boolean = false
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

/**
 * AMOLED switch, same rule as the desktop CSS: absolute black on every dark
 * palette, absolute white on every light one, whatever the interface identity.
 */
fun tokensFor(style: ThemeStyle, light: Boolean, amoled: Boolean = false): Tokens {
    val base = when (style) {
        ThemeStyle.HARNESS -> if (light) LightTokens else DarkTokens
        ThemeStyle.CLAUDE -> if (light) ClaudeLightTokens else ClaudeDarkTokens
        ThemeStyle.GPT -> if (light) GptLightTokens else GptDarkTokens
    }
    if (!amoled) return base
    return if (light) base.copy(
        bg = Color(0xFFFFFFFF), surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFF3F5F4), surface3 = Color(0xFFE6E9E8),
        line = Color(0xFFD8DEDB), lineStrong = Color(0xFFB7C1BC)
    ) else base.copy(
        bg = Color(0xFF000000), surface = Color(0xFF07090A),
        surface2 = Color(0xFF101315), surface3 = Color(0xFF181C1F),
        line = Color(0xFF1F2429), lineStrong = Color(0xFF333A40)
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
    val tokens = tokensFor(style, light, amoled)
    val scheme = if (light) {
        lightColorScheme(
            primary = tokens.accent, background = tokens.bg, surface = tokens.surface,
            onPrimary = Color.White, onBackground = tokens.text, onSurface = tokens.text,
            surfaceVariant = tokens.surface2, outline = tokens.line, error = tokens.danger
        )
    } else {
        darkColorScheme(
            primary = tokens.accent, background = tokens.bg, surface = tokens.surface,
            onPrimary = Color.White, onBackground = tokens.text, onSurface = tokens.text,
            surfaceVariant = tokens.surface2, outline = tokens.line, error = tokens.danger
        )
    }
    MaterialTheme(colorScheme = scheme, typography = Typography()) {
        CompositionLocalProvider(LocalTokens provides tokens) {
            content()
        }
    }
}
