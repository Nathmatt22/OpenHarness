package io.openharness.mobile.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.TurnStep
import io.openharness.mobile.util.TurnTimelineState
import io.openharness.mobile.util.formatStepDuration
import io.openharness.mobile.util.formatStepTime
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

/**
 * Dots plus the real status of the turn (context, waiting, reasoning, writing,
 * tool call…). Tapping the status unfolds the full timeline of the steps the
 * assistant really went through, with start time and duration.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinkingStatus(
    tokens: Tokens,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    fontSize: Int = 12
) {
    val state by vm.state.collectAsState()
    val timeline = state.timeline
    var open by remember { mutableStateOf(false) }
    val active = timeline.activeStep
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(tokens.shape(99.dp))
            .clickable(enabled = timeline.steps.isNotEmpty()) { open = true }
            .padding(vertical = 2.dp, horizontal = 2.dp)
    ) {
        ThinkingDots(tokens)
        Spacer(Modifier.width(9.dp))
        Crossfade(
            targetState = vm.turnStepLabel(active),
            animationSpec = tween(320),
            label = "thinking-status"
        ) { text ->
            Text(text, color = tokens.text3, fontSize = fontSize.sp)
        }
        if (timeline.steps.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Text("›", color = tokens.text3, fontSize = fontSize.sp)
        }
    }
    if (open) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = sheetState,
            containerColor = tokens.surface,
            contentColor = tokens.text,
            shape = tokens.shape(22.dp),
            tonalElevation = 0.dp,
            dragHandle = {
                Box(
                    Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(42.dp)
                        .height(4.dp)
                        .clip(tokens.shape(99.dp))
                        .background(tokens.lineStrong)
                )
            }
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 18.dp, end = 18.dp, bottom = 18.dp)
            ) {
                Text(
                    vm.t("think.timelineTitle"),
                    color = tokens.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
                Text(vm.t("think.tapHint"), color = tokens.text3, fontSize = 11.sp)
                Spacer(Modifier.height(14.dp))
                if (timeline.steps.isEmpty()) {
                    Text(vm.t("think.timelineEmpty"), color = tokens.text3, fontSize = 12.5.sp)
                } else {
                    TimelineSteps(tokens, timeline, vm)
                }
            }
        }
    }
}

@Composable
private fun TimelineSteps(tokens: Tokens, timeline: TurnTimelineState, vm: AppViewModel) {
    // Tick once a second while visible so the running step's duration advances.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timeline.steps.size) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        timeline.steps.forEach { step ->
            TimelineRow(tokens, step, now, vm)
        }
    }
}

@Composable
private fun TimelineRow(tokens: Tokens, step: TurnStep, now: Long, vm: AppViewModel) {
    Row(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(tokens.circleShape)
                .background(if (step.running) tokens.accent else tokens.lineStrong)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                vm.turnStepLabel(step),
                color = if (step.running) tokens.text else tokens.text2,
                fontSize = 13.sp,
                fontWeight = if (step.running) FontWeight.Medium else FontWeight.Normal
            )
            val timing = buildString {
                append(formatStepTime(step.startedAt))
                append(" · ")
                append(formatStepDuration(step.durationMs(now)))
                if (step.running) append(" · ").append(vm.t("think.running"))
            }
            Spacer(Modifier.height(2.dp))
            Text(timing, color = tokens.text3, fontSize = 10.5.sp)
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
