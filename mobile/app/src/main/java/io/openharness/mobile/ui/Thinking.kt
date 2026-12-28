package io.openharness.mobile.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.ui.theme.Tokens
import kotlinx.coroutines.delay
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * Three dots breathing in sequence, the “reasoning” pulse used by the chat
 * surfaces. Driven by one linear phase so no experimental animation APIs are
 * needed on older Compose versions.
 */
@Composable
fun ThinkingDots(
    tokens: Tokens,
    size: Dp = 5.dp,
    color: androidx.compose.ui.graphics.Color = tokens.accent
) {
    val transition = rememberInfiniteTransition(label = "thinking-dots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "thinking-phase"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(size * 0.8f)
    ) {
        repeat(3) { index ->
            val shifted = (phase + index * 0.17f) % 1f
            val wave = if (shifted < 0.5f) shifted * 2f else (1f - shifted) * 2f
            Box(
                Modifier
                    .size(size)
                    .graphicsLayer {
                        scaleX = 0.8f + wave * 0.35f
                        scaleY = 0.8f + wave * 0.35f
                        alpha = 0.3f + wave * 0.7f
                    }
                    .clip(tokens.circleShape)
                    .background(color)
            )
        }
    }
}

/** Dots plus a rotating status line, e.g. “Réflexion… · Lecture du contexte…”. */
@Composable
fun ThinkingStatus(
    tokens: Tokens,
    phrases: List<String>,
    modifier: Modifier = Modifier,
    fontSize: Int = 12
) {
    var index by remember(phrases) { mutableIntStateOf(0) }
    LaunchedEffect(phrases) {
        if (phrases.size <= 1) return@LaunchedEffect
        while (true) {
            delay(2600)
            index = (index + 1) % phrases.size
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        ThinkingDots(tokens)
        Spacer(Modifier.width(9.dp))
        Crossfade(
            targetState = phrases.getOrElse(index) { "" },
            animationSpec = tween(420),
            label = "thinking-status"
        ) { text ->
            Text(text, color = tokens.text3, fontSize = fontSize.sp)
        }
    }
}

/** Inline activity pulse for bubbles that are still receiving tokens. */
@Composable
fun StreamingDots(tokens: Tokens, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        ThinkingDots(tokens, size = 4.dp, color = tokens.text3)
    }
}
