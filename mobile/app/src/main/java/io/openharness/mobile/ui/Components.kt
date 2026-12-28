package io.openharness.mobile.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.R
import io.openharness.mobile.data.Attachment
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.ui.theme.fontFamilyFor
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/** Three-line menu button shared by the chat agent row and every screen header. */
@Composable
fun HarnessMenuButton(
    tokens: Tokens,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(if (tokens.material) tokens.circleShape else tokens.shape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = HarnessIcons.of("menu"),
            contentDescription = description,
            tint = tokens.text2,
            modifier = Modifier.size(21.dp)
        )
    }
}

/** Small icon action used in the agent row and screen headers (settings, refresh…). */
@Composable
fun HarnessNavIconButton(
    icon: String,
    tokens: Tokens,
    description: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(if (tokens.material) tokens.circleShape else tokens.shape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = HarnessIcons.of(icon),
            contentDescription = description,
            tint = tokens.text2,
            modifier = Modifier.size(19.dp)
        )
    }
}

/**
 * Paperclip button shared by the three themes: “Photos” opens the gallery,
 * “Fichiers” opens the document picker (PDF, text, anything else).
 */
@Composable
fun AttachButton(
    vm: AppViewModel,
    tokens: Tokens,
    size: Dp = 30.dp,
    shape: Shape? = null,
    label: String? = null,
    onPicked: ((List<Uri>) -> Unit)? = null
) {
    var open by remember { mutableStateOf(false) }
    val handle: (List<Uri>) -> Unit = onPicked ?: { uris -> vm.addAttachments(uris) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        handle(uris)
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handle(uris)
    }
    Box {
        if (label != null) {
            Row(
                modifier = Modifier
                    .clip(shape ?: tokens.shape(9.dp))
                    .background(tokens.surface2)
                    .clickable { open = true }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HarnessIcons.of("attach"),
                    contentDescription = vm.t("chat.attach"),
                    tint = tokens.text2,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(label, color = tokens.text2, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
        } else {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(shape ?: tokens.shape(9.dp))
                    .background(tokens.surface2)
                    .clickable { open = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("attach"),
                    contentDescription = vm.t("chat.attach"),
                    tint = tokens.text2,
                    modifier = Modifier.size(size * 0.55f)
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(vm.t("chat.attachPhotos"), fontSize = 13.sp) },
                onClick = { open = false; photos.launch("image/*") }
            )
            DropdownMenuItem(
                text = { Text(vm.t("chat.attachFiles"), fontSize = 13.sp) },
                onClick = { open = false; documents.launch(arrayOf("*/*")) }
            )
        }
    }
}

/** Cards above the input: each pending file can be removed before sending. */
@Composable
fun PendingAttachments(state: UiState, vm: AppViewModel, tokens: Tokens) {
    AttachmentChips(
        state.attachments, tokens,
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 2.dp)
    ) { index -> vm.removeAttachment(index) }
}

/** Removable file chips, shared by the chat composer and the study form. */
@Composable
fun AttachmentChips(
    files: List<Attachment>,
    tokens: Tokens,
    contentPadding: PaddingValues = PaddingValues(top = 2.dp, bottom = 2.dp),
    onRemove: (Int) -> Unit
) {
    if (files.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        itemsIndexed(files) { index, file ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(tokens.shape(9.dp))
                    .background(tokens.surface2)
                    .padding(start = 8.dp, end = 2.dp, top = 3.dp, bottom = 3.dp)
            ) {
                Icon(
                    HarnessIcons.of(if (file.kind == "image") "image" else "attach"),
                    contentDescription = null,
                    tint = tokens.text3,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    file.name,
                    color = tokens.text2,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    modifier = Modifier.widthIn(max = 150.dp)
                )
                Spacer(Modifier.width(2.dp))
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(tokens.circleShape)
                        .clickable { onRemove(index) },
                    contentAlignment = Alignment.Center
                ) {
                    Text("×", color = tokens.text3, fontSize = 13.sp)
                }
            }
        }
    }
}

/** File names under a sent message. */
@Composable
fun AttachmentNames(attachments: List<Attachment>, tokens: Tokens) {
    if (attachments.isEmpty()) return
    Spacer(Modifier.height(4.dp))
    Text(
        attachments.joinToString(" · ") { "📎 ${it.name}" },
        color = tokens.text3,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        maxLines = 3
    )
}

@Composable
fun BrandMark(tokens: Tokens, size: Int = 34) {
    // Le Pont sign: cream tile, white stems, iris-to-coral arch.
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(tokens.shape((size / 3.4).dp)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val u = this.size.minDimension / 512f
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFFF6F3FF), Color(0xFFE6EBFF)),
                    start = Offset.Zero,
                    end = Offset(this.size.width, this.size.height)
                ),
                cornerRadius = CornerRadius(116f * u, 116f * u)
            )
            val stem = Stroke(width = 56f * u, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(180f * u, 112f * u), Offset(180f * u, 400f * u), strokeWidth = stem.width, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(332f * u, 112f * u), Offset(332f * u, 400f * u), strokeWidth = stem.width, cap = StrokeCap.Round)
            val arch = Path().apply {
                moveTo(180f * u, 288f * u)
                quadraticBezierTo(256f * u, 196f * u, 332f * u, 288f * u)
            }
            drawPath(
                path = arch,
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF5A4BDB), Color(0xFFE45873)),
                    start = Offset(180f * u, 242f * u),
                    end = Offset(332f * u, 288f * u)
                ),
                style = Stroke(width = 48f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

/** Wordmark « OpenHarness »: Open roman, Harness italic with the Pont gradient. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
@Composable
fun BrandBlock(tokens: Tokens) {
    val dark = tokens.text.luminance() > 0.5f
    val openColor = if (dark) Color.White else Color(0xFF0C0D11)
    val gradient = if (dark) {
        listOf(Color(0xFF9A8BFF), Color(0xFFFF8298))
    } else {
        listOf(Color(0xFF5A4BDB), Color(0xFFE45873))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Open",
            style = TextStyle(
                fontFamily = FontFamily(Font(R.font.oh_display_regular, FontWeight.Normal, FontStyle.Normal)),
                fontWeight = FontWeight.Normal,
                fontSize = 28.sp,
                lineHeight = 28.sp,
                letterSpacing = (-0.018f * 28f).sp,
                color = openColor
            ),
            modifier = Modifier.alignByBaseline()
        )
        Text(
            "Harness",
            style = TextStyle(
                fontFamily = FontFamily(Font(R.font.oh_display_italic, FontWeight.Normal, FontStyle.Italic)),
                fontWeight = FontWeight.Normal,
                fontSize = 28.sp,
                lineHeight = 28.sp,
                letterSpacing = (-0.012f * 28f).sp,
                brush = Brush.linearGradient(gradient)
            ),
            modifier = Modifier.alignByBaseline().padding(start = 1.dp)
        )
    }
}

@Composable
fun Eyebrow(text: String, tokens: Tokens, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = tokens.text3,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
        modifier = modifier
    )
}

@Composable
fun PageTitle(text: String, tokens: Tokens, size: Int = 24) {
    Text(
        if (tokens.mono) "> $text \u2588" else text,
        color = tokens.text,
        fontSize = size.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = fontFamilyFor(tokens)
    )
}

@Composable
fun SectionHeader(text: String, tokens: Tokens) {
    Text(
        if (tokens.mono) "$ $text" else text,
        color = tokens.text,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 2.dp)
    )
}

@Composable
fun Caption(text: String, tokens: Tokens, modifier: Modifier = Modifier) {
    Text(text, color = tokens.text3, fontSize = 12.sp, modifier = modifier)
}

@Composable
fun Pill(text: String, tokens: Tokens, icon: ImageVector? = null, ok: Boolean? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(tokens.shape(if (tokens.material) 8.dp else 99.dp))
            .background(tokens.surface2)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        if (ok != null) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(tokens.shape(99.dp))
                    .background(if (ok) tokens.ok else tokens.danger)
            )
            Spacer(Modifier.width(6.dp))
        }
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tokens.text2, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = tokens.text2, fontSize = 11.sp)
    }
}

@Composable
fun HarnessButton(
    label: String,
    tokens: Tokens,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val tonal = tokens.material && !primary && tokens.secondaryContainer != Color.Unspecified
    val background by animateColorAsState(
        when {
            !enabled -> tokens.surface2
            primary -> tokens.accent
            tonal -> tokens.secondaryContainer
            else -> tokens.surface
        },
        tween(200), label = "btn-bg"
    )
    val contentColor = when {
        primary -> tokens.accentInk
        tonal -> tokens.onSecondaryContainer
        else -> tokens.text
    }
    val shape = tokens.shape(if (tokens.material) 20.dp else 10.dp)
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .animateContentSize(tween(220))
            .clip(shape)
            .background(background)
            .then(if (!primary && !tonal && enabled) Modifier.border(1.dp, tokens.line, shape) else Modifier)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = if (tokens.material) 18.dp else 14.dp, vertical = 11.dp)
    ) {
        if (icon != null) {
            Icon(
                icon, contentDescription = null,
                tint = if (primary || tonal) contentColor else tokens.text2,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(7.dp))
        }
        Text(
            label,
            color = contentColor.copy(alpha = if (enabled) 1f else 0.5f),
            fontSize = 13.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
fun HarnessCard(tokens: Tokens, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = tokens.shape(16.dp)
    Box(
        modifier = modifier
            .animateContentSize(tween(240))
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.surface)
            .then(if (tokens.material) Modifier else Modifier.border(1.dp, tokens.line, shape))
            .padding(16.dp)
    ) { Column { content() } }
}

@Composable
fun Divider(tokens: Tokens, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(tokens.line))
}
