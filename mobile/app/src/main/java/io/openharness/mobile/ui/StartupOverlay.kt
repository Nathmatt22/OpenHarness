@file:OptIn(
    androidx.compose.ui.graphics.ExperimentalGraphicsApi::class,
    androidx.compose.ui.text.ExperimentalTextApi::class,
)

package io.openharness.mobile.ui

/**
 * OpenHarness · Le Pont — surcouche de démarrage (Android, Jetpack Compose).
 *
 * Intégration (aucune dépendance nouvelle, androidx.compose déjà présent) :
 *   1. Copier res/font/oh_display_regular.ttf et oh_display_italic.ttf
 *      dans mobile/app/src/main/res/font/.
 *   2. Copier ce fichier dans mobile/app/src/main/java/io/openharness/mobile/ui/.
 *   3. Dans HarnessApp (ou MainActivity), envelopper le contenu dans un Box :
 *
 *        var showStartup by rememberSaveable { mutableStateOf(true) } // pas de rejeu à la rotation
 *        Box(Modifier.fillMaxSize()) {
 *            AppContent(...)                         // l’app, inchangée
 *            if (showStartup) {
 *                StartupOverlay(appReady = appReady) { showStartup = false }
 *            }
 *        }
 *
 *      `appReady` = true quand l’app a peint son premier écran (par ex. après
 *      le premier chargement d’état ; `true` convient pour un test).
 *      `savedInstanceState == null` évite de rejouer l’animation à la rotation.
 *
 *   4. Thème natif : `windowBackground` = #0C0D11 (values/themes.xml).
 *      Android 12+ : splash sans icône (values-v31/themes.xml) :
 *        <item name="android:windowSplashScreenBackground">#0C0D11</item>
 *        <item name="android:windowSplashScreenAnimatedIcon">@android:color/transparent</item>
 *      La première image Compose est ce même fond Encre : aucun flash.
 *
 * Timings : startup/timings.json (1 500 ms + 300 ms de fondu = 1 800 ms).
 * Réduire les animations : ANIMATOR_DURATION_SCALE == 0 → état final 250 ms + fondu 150 ms.
 */

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.openharness.mobile.R

// ── Constantes (miroir de startup/timings.json) ──────────────────────────────
private const val CORE_MS = 1500f
private const val FADE_MS = 300f
private const val REDUCED_HOLD_MS = 250f
private const val REDUCED_FADE_MS = 150f

private const val TILE_DELAY_MS = 80f
private const val TILE_DURATION_MS = 220f
private const val STEMS_DELAY_MS = 160f
private const val STEMS_DURATION_MS = 320f
private const val ARCH_DELAY_MS = 480f
private const val ARCH_DURATION_MS = 340f
private const val HALO_DELAY_MS = 800f
private const val HALO_DURATION_MS = 320f
private const val OPEN_DELAY_MS = 930f
private const val OPEN_DURATION_MS = 270f
private const val HARNESS_DELAY_MS = 1000f
private const val HARNESS_DURATION_MS = 270f
private const val TAGLINE_DELAY_MS = 1230f
private const val TAGLINE_DURATION_MS = 220f

private val ENTER: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val TRACE: Easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val EXIT: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

private const val OVERLAY_BG = 0xFF0C0D11
private const val TILE_A = 0xFFF6F3FF
private const val TILE_B = 0xFFE6EBFF
private const val ARCH_A = 0xFF5A4BDB
private const val ARCH_B = 0xFFE45873
private const val WORD_A = 0xFF9A8BFF
private const val WORD_B = 0xFFFF8298

private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)
private fun progress(t: Float, delayMs: Float, durationMs: Float): Float = clamp01((t - delayMs) / durationMs)

/**
 * @param appReady true quand l’app a peint son premier écran. La sortie attend ce signal.
 * @param onFinished appelé une fois, quand le fondu de sortie est terminé : retirer la surcouche.
 * @param forceReducedMotion null = réglage système ; true/false pour forcer (tests, aperçu).
 */
@Composable
fun StartupOverlay(
    appReady: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    forceReducedMotion: Boolean? = null,
) {
    val context = LocalContext.current
    val systemReduced = remember { animatorScaleIsZero(context) }
    val reduced = forceReducedMotion ?: systemReduced

    val currentAppReady by rememberUpdatedState(appReady)
    val currentOnFinished by rememberUpdatedState(onFinished)
    val holdMs = if (reduced) REDUCED_HOLD_MS else CORE_MS
    val fadeMs = if (reduced) REDUCED_FADE_MS else FADE_MS

    // Horloge unique : t en ms depuis le premier frame. Tout le reste en dérive.
    var tMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(reduced) {
        var startNs = 0L
        var readyAtMs: Float? = null
        while (true) {
            val frameNs = withFrameNanos { it }
            if (startNs == 0L) startNs = frameNs
            val raw = (frameNs - startNs) / 1_000_000f
            if (currentAppReady && readyAtMs == null) readyAtMs = raw
            // Tant que l’app n’est pas prête, on gèle l’état final (pas de recomposition inutile).
            tMs = if (readyAtMs == null) minOf(raw, holdMs) else raw
            val readyAt = readyAtMs
            if (readyAt != null) {
                val fadeStart = maxOf(holdMs, readyAt)
                if (raw >= fadeStart + fadeMs) {
                    currentOnFinished()
                    break
                }
            }
        }
    }

    val t = tMs
    val iconAlpha = if (reduced) 1f else ENTER.transform(progress(t, TILE_DELAY_MS, TILE_DURATION_MS))
    val iconScale = if (reduced) 1f else 0.94f + 0.06f * iconAlpha
    val stemsP = if (reduced) 1f else TRACE.transform(progress(t, STEMS_DELAY_MS, STEMS_DURATION_MS))
    val archP = if (reduced) 1f else TRACE.transform(progress(t, ARCH_DELAY_MS, ARCH_DURATION_MS))
    val haloP = if (reduced) 0f else progress(t, HALO_DELAY_MS, HALO_DURATION_MS)
    val haloScale = 0.5f + 0.9f * ENTER.transform(clamp01(haloP * 1.25f))
    val haloAlpha = if (reduced) 0f else (1f - haloP) * ENTER.transform(clamp01(haloP * 6f)) * 0.85f
    val openP = if (reduced) 1f else ENTER.transform(progress(t, OPEN_DELAY_MS, OPEN_DURATION_MS))
    val harnessP = if (reduced) 1f else ENTER.transform(progress(t, HARNESS_DELAY_MS, HARNESS_DURATION_MS))
    val taglineP = if (reduced) 1f else ENTER.transform(progress(t, TAGLINE_DELAY_MS, TAGLINE_DURATION_MS))

    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(100f)
            .background(Color(OVERLAY_BG))
            // Bloque les interactions avec l’app tant que la surcouche est là.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 10.dp)) {
            Canvas(
                modifier = Modifier
                    .size(112.dp)
                    .graphicsLayer {
                        alpha = iconAlpha
                        scaleX = iconScale
                        scaleY = iconScale
                    },
            ) {
                val u = size.minDimension / 512f
                // Tuile claire #F6F3FF → #E6EBFF, coins 116 / 512.
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(TILE_A), Color(TILE_B)),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(116f * u, 116f * u),
                )

                val stroke = Stroke(width = 56f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)

                // Montants gauche et droit, simultanés, de haut en bas.
                if (stemsP > 0f) {
                    val left = Path().apply { moveTo(180f * u, 112f * u); lineTo(180f * u, 400f * u) }
                    val right = Path().apply { moveTo(332f * u, 112f * u); lineTo(332f * u, 400f * u) }
                    val pm = PathMeasure()
                    val dst = Path()
                    pm.setPath(left, false)
                    pm.getSegment(0f, pm.length * stemsP, dst, true)
                    drawPath(dst, Color.White, style = stroke)
                    dst.reset()
                    pm.setPath(right, false)
                    pm.getSegment(0f, pm.length * stemsP, dst, true)
                    drawPath(dst, Color.White, style = stroke)
                }

                // Arche : M180 288 Q256 196 332 288, de gauche à droite.
                if (archP > 0f) {
                    val arch = Path().apply {
                        moveTo(180f * u, 288f * u)
                        quadraticBezierTo(256f * u, 196f * u, 332f * u, 288f * u)
                    }
                    val pm = PathMeasure()
                    val dst = Path()
                    pm.setPath(arch, false)
                    pm.getSegment(0f, pm.length * archP, dst, true)
                    drawPath(
                        path = dst,
                        brush = Brush.linearGradient(
                            colors = listOf(Color(ARCH_A), Color(ARCH_B)),
                            start = Offset(180f * u, 242f * u),
                            end = Offset(332f * u, 288f * u),
                        ),
                        style = Stroke(width = 48f * u, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                // Halo au sommet de l’arche (256, 242), rayon 26.
                if (haloAlpha > 0.001f) {
                    drawCircle(
                        color = Color.White,
                        radius = 26f * u * haloScale,
                        center = Offset(256f * u, 242f * u),
                        alpha = haloAlpha,
                    )
                }
            }

            Row(modifier = Modifier.padding(top = 24.dp)) {
                Text(
                    text = "Open",
                    style = TextStyle(
                        fontFamily = FontFamily(Font(R.font.oh_display_regular, FontWeight.Normal, FontStyle.Normal)),
                        fontWeight = FontWeight.Normal,
                        fontSize = 31.sp,
                        lineHeight = 31.sp,
                        letterSpacing = (-0.018f * 31f).sp,
                        color = Color.White,
                    ),
                    modifier = Modifier
                        .alignByBaseline()
                        .graphicsLayer {
                            alpha = openP
                            translationY = (1f - openP) * 10.dp.toPx()
                        },
                )
                Text(
                    text = "Harness",
                    style = TextStyle(
                        fontFamily = FontFamily(Font(R.font.oh_display_italic, FontWeight.Normal, FontStyle.Italic)),
                        fontWeight = FontWeight.Normal,
                        fontSize = 31.sp,
                        lineHeight = 31.sp,
                        letterSpacing = (-0.012f * 31f).sp,
                        // Dégradé éclairé pour l’italique sur fond Encre.
                        // Par défaut, le dégradé couvre la largeur du texte.
                        brush = Brush.linearGradient(colors = listOf(Color(WORD_A), Color(WORD_B))),
                    ),
                    modifier = Modifier
                        .alignByBaseline()
                        .graphicsLayer {
                            alpha = harnessP
                            translationY = (1f - harnessP) * 10.dp.toPx()
                        },
                )
            }

            Text(
                text = "One Platform. Multiple AI Agents.",
                style = TextStyle(
                    fontSize = 10.5.sp,
                    lineHeight = 15.75.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = (0.03f * 10.5f).sp,
                    color = Color.White,
                ),
                modifier = Modifier
                    .padding(top = 11.dp)
                    .graphicsLayer {
                        alpha = taglineP * 0.62f
                        translationY = (1f - taglineP) * 8.dp.toPx()
                    },
            )
        }
    }
}

/** Lit le réglage système « Supprimer les animations » (échelle d’animation == 0). */
private fun animatorScaleIsZero(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Exception) {
    false
}
