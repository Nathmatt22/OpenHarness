package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import io.openharness.mobile.ui.theme.fontFamilyFor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.Markdown
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * Dependency-free Markdown renderer for chat answers, matching the desktop
 * subset: headings, bold/italic, inline code, fenced code blocks, lists,
 * quotes, rules and clickable http(s) links.
 */
@Composable
fun MarkdownText(
    source: String,
    tokens: Tokens,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier
) {
    val blocks = remember(source) { Markdown.blocks(source) }
    Column(modifier) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            when (block.type) {
                "code" -> CodeBlock(block.lines.getOrNull(0) ?: "", block.lines.getOrNull(1) ?: "", tokens)
                "hr" -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(tokens.line)
                )
                "quote" -> QuoteBlock(block.lines, tokens, fontSize, lineHeight)
                "ul" -> Column {
                    block.lines.forEach { item ->
                        ListRow("•", item, tokens, fontSize, lineHeight)
                    }
                }
                "ol" -> Column {
                    block.lines.forEachIndexed { number, item ->
                        ListRow("${number + 1}.", item, tokens, fontSize, lineHeight)
                    }
                }
                "h1", "h2", "h3", "h4" -> HeadingBlock(block.type, block.lines.firstOrNull() ?: "", tokens)
                else -> InlineText(block.lines.joinToString("\n"), tokens, fontSize, lineHeight)
            }
        }
    }
}

@Composable
private fun HeadingBlock(level: String, text: String, tokens: Tokens) {
    val size = when (level) {
        "h1" -> 18.sp
        "h2" -> 16.sp
        "h3" -> 14.5.sp
        else -> 13.5.sp
    }
    val annotated = remember(text, tokens) { inlineMarkdown(text, tokens) }
    Text(
        annotated,
        color = tokens.text,
        fontSize = size,
        lineHeight = size * 1.35f,
        fontWeight = FontWeight.SemiBold,
        fontFamily = fontFamilyFor(tokens)
    )
}

@Composable
private fun ListRow(
    marker: String,
    text: String,
    tokens: Tokens,
    fontSize: TextUnit,
    lineHeight: TextUnit
) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            marker,
            color = tokens.accent,
            fontSize = fontSize,
            lineHeight = lineHeight,
            modifier = Modifier.width(18.dp)
        )
        InlineText(text, tokens, fontSize, lineHeight, Modifier.weight(1f))
    }
}

@Composable
private fun QuoteBlock(
    lines: List<String>,
    tokens: Tokens,
    fontSize: TextUnit,
    lineHeight: TextUnit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(tokens.shape(8.dp))
            .background(tokens.surface2)
    ) {
        Box(
            Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(tokens.lineStrong)
        )
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
            InlineText(lines.joinToString("\n"), tokens, fontSize, lineHeight)
        }
    }
}

@Composable
private fun CodeBlock(lang: String, code: String, tokens: Tokens) {
    val lines = remember(code) { code.split('\n') }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(9.dp))
            .background(tokens.surface)
            .border(1.dp, tokens.line, tokens.shape(9.dp))
            .padding(10.dp)
    ) {
        if (lang.isNotBlank()) {
            Text(
                lang.uppercase(),
                color = tokens.text3,
                fontSize = 9.sp,
                letterSpacing = 0.5.sp,
                fontFamily = FontFamily.Monospace
            )
            Spacer(Modifier.height(4.dp))
        }
        if (lines.size > 40) {
            // Long code blocks are laid out lazily in a bounded box: a single
            // 600-line Text relayout on every token froze the chat UI.
            LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                items(lines) { line ->
                    Text(
                        line.ifEmpty { " " },
                        color = tokens.text,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        } else {
            Text(
                code,
                color = tokens.text,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.horizontalScroll(rememberScrollState())
            )
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun InlineText(
    text: String,
    tokens: Tokens,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier
) {
    val annotated = remember(text, tokens) { inlineMarkdown(text, tokens) }
    val uriHandler = LocalUriHandler.current
    ClickableText(
        text = annotated,
        style = TextStyle(color = tokens.text, fontSize = fontSize, lineHeight = lineHeight),
        modifier = modifier,
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let { annotation ->
                try {
                    uriHandler.openUri(annotation.item)
                } catch (_: Throwable) {
                    // An unopenable link stays inert rather than crashing the chat.
                }
            }
        }
    )
}

// `code` | [label](url) | **bold** | *italic* | bare url
private val inlinePattern = Regex(
    "`([^`\\n]+)`" +
        "|\\[([^\\]\\n]+)\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)" +
        "|\\*\\*([^*\\n]+)\\*\\*" +
        "|\\*([^*\\n]+)\\*" +
        "|(https?://[^\\s<>\"']+)"
)

private fun cleanUrl(url: String): String {
    var trimmed = url.trim().removePrefix("<").removeSuffix(">")
    if (trimmed.endsWith(")") && !trimmed.contains("(")) trimmed = trimmed.dropLast(1)
    return trimmed
}

private fun isOpenable(url: String): Boolean =
    url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:")

/** Inline spans on top of an AnnotatedString; Compose renders text inertly. */
private fun inlineMarkdown(text: String, tokens: Tokens): AnnotatedString {
    val builder = AnnotatedString.Builder()
    var cursor = 0
    for (match in inlinePattern.findAll(text)) {
        val start = match.range.first
        if (start > cursor) builder.append(text.substring(cursor, start))
        val groups = match.groupValues
        when {
            groups[1].isNotEmpty() -> builder.withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = tokens.surface2,
                    color = tokens.text
                )
            ) { append(groups[1]) }

            groups[2].isNotEmpty() -> {
                val url = cleanUrl(groups[3])
                if (isOpenable(url)) {
                    builder.pushStringAnnotation("URL", url)
                    builder.withStyle(linkStyle(tokens)) { append(groups[2]) }
                    builder.pop()
                } else {
                    builder.append(match.value)
                }
            }

            groups[4].isNotEmpty() -> builder.withStyle(
                SpanStyle(fontWeight = FontWeight.Bold)
            ) { append(groups[4]) }

            groups[5].isNotEmpty() -> builder.withStyle(
                SpanStyle(fontStyle = FontStyle.Italic)
            ) { append(groups[5]) }

            groups[6].isNotEmpty() -> {
                var url = groups[6]
                var tail = ""
                while (url.isNotEmpty() && url.last() in ".,;:!?") {
                    tail = url.last() + tail
                    url = url.dropLast(1)
                }
                if (url.endsWith(")") && !url.contains("(")) {
                    tail = ")" + tail
                    url = url.dropLast(1)
                }
                if (isOpenable(url)) {
                    builder.pushStringAnnotation("URL", url)
                    builder.withStyle(linkStyle(tokens)) { append(url) }
                    builder.pop()
                    builder.append(tail)
                } else {
                    builder.append(match.value)
                }
            }

            else -> builder.append(match.value)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) builder.append(text.substring(cursor))
    return builder.toAnnotatedString()
}

private fun linkStyle(tokens: Tokens) = SpanStyle(
    color = tokens.accent,
    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
)
