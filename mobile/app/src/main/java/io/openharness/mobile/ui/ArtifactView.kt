package io.openharness.mobile.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.Artifacts
import io.openharness.mobile.util.Design
import io.openharness.mobile.util.MessagePart
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * One answer body: plain text, with each ```html block replaced by an artifact
 * card. Shared by the OpenHarness, Claude and GPT chat screens.
 */
@Composable
fun MessageContent(
    content: String,
    tokens: Tokens,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    t: (String) -> String,
    onOpenArtifact: (MessagePart.Artifact) -> Unit,
    modifier: Modifier = Modifier
) {
    val parts = remember(content) { Artifacts.extract(content) }
    Column(modifier) {
        parts.forEachIndexed { index, part ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            when (part) {
                is MessagePart.Text -> MarkdownText(
                    source = part.value,
                    tokens = tokens,
                    fontSize = fontSize,
                    lineHeight = lineHeight
                )
                is MessagePart.Artifact -> ArtifactInline(part, tokens, t) { onOpenArtifact(part) }
                is MessagePart.Widget -> WidgetInline(part, tokens, t)
            }
        }
    }
}

/**
 * The artifact rendered inline in the conversation: a compact frame that runs
 * the page directly (Chronometer, calculator…), with Code and Expand actions.
 */
@Composable
private fun ArtifactInline(
    part: MessagePart.Artifact,
    tokens: Tokens,
    t: (String) -> String,
    onExpand: () -> Unit
) {
    var showCode by remember(part.index) { mutableStateOf(false) }
    var heightDp by remember(part.index) { mutableStateOf(220f) }
    val lineCount = remember(part.code) { part.code.count { it == '\n' } + 1 }
    val autoPreview = remember(part.code) { Artifacts.shouldAutoPreview(part, lineCount) }
    val webView = remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webView.value?.destroy()
            webView.value = null
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(12.dp))
            .background(tokens.surface)
            .border(1.dp, tokens.lineStrong, tokens.shape(12.dp))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(tokens.shape(7.dp))
                    .background(tokens.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("code"), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    part.title.ifBlank { t("artifact.untitled") },
                    color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${part.lang.uppercase()} · $lineCount ${t("artifact.lines")}",
                    color = tokens.text3, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace
                )
            }
            InlineAction(if (showCode) t("artifact.preview") else t("artifact.code"), tokens) {
                showCode = !showCode
            }
            InlineAction(t("artifact.expand"), tokens, onExpand)
        }

        when {
            part.open -> Text(
                t("artifact.generating"),
                color = tokens.text3, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
            )
            showCode -> if (lineCount > 120) {
                // Lazy code viewer: a 600-line block must not lay out as one Text.
                val codeLines = remember(part.code) { part.code.split('\n') }
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    items(codeLines) { line ->
                        Text(
                            line.ifEmpty { " " },
                            color = tokens.text, fontSize = 11.5.sp, lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        part.code,
                        color = tokens.text, fontSize = 11.5.sp, lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            autoPreview -> AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heightDp.dp),
                factory = { context ->
                    val view = inlineWebView(context, part) { heightDp = it }
                    webView.value = view
                    view
                },
                update = { view ->
                    if (view.tag != part.code) {
                        view.tag = part.code
                        view.loadDataWithBaseURL(
                            null, Artifacts.document(part), "text/html", "UTF-8", null
                        )
                    }
                }
            )
            else -> Text(
                t("artifact.largePreview"),
                color = tokens.text3, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
            )
        }
    }
}

/** A WebView sized to the page, clamped so one answer cannot fill the thread. */
@SuppressLint("SetJavaScriptEnabled")
private fun inlineWebView(
    context: android.content.Context,
    part: MessagePart.Artifact,
    onMeasured: (Float) -> Unit
): WebView {
    val view = WebView(context)
    view.settings.javaScriptEnabled = true
    view.settings.domStorageEnabled = true
    view.settings.allowFileAccess = false
    view.settings.allowContentAccess = false
    view.settings.setSupportMultipleWindows(false)
    view.settings.javaScriptCanOpenWindowsAutomatically = false
    view.settings.mediaPlaybackRequiresUserGesture = true
    view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    view.setBackgroundColor(AndroidColor.WHITE)
    view.tag = part.code
    view.webViewClient = object : WebViewClient() {
        override fun onPageFinished(web: WebView, url: String?) {
            web.evaluateJavascript(
                "(function(){var d=document.documentElement,b=document.body;" +
                    "return Math.max(d?d.scrollHeight:0,b?b.scrollHeight:0);})()"
            ) { value ->
                val px = value?.trim('"')?.toFloatOrNull() ?: return@evaluateJavascript
                val density = web.resources.displayMetrics.density
                if (density > 0f) onMeasured((px / density).coerceIn(150f, 380f))
            }
        }
    }
    view.loadDataWithBaseURL(null, Artifacts.document(part), "text/html", "UTF-8", null)
    return view
}

@Composable
private fun InlineAction(label: String, tokens: Tokens, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(tokens.shape(7.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(label, color = tokens.text2, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * Full preview: the page runs in a WebView with JavaScript on, but with file
 * and content access off, so it cannot read the device or the application's
 * private storage. Mirrors the desktop sandboxed iframe.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArtifactDialog(
    part: MessagePart.Artifact,
    tokens: Tokens,
    t: (String) -> String,
    onDismiss: () -> Unit
) {
    val isDesign = part.lang == "design"
    var tab by remember(part.index) { mutableStateOf(0) }
    var copied by remember(part.index) { mutableStateOf(false) }
    var designProject by remember(part.index) { mutableStateOf(if (isDesign) Design.tryParse(part.code) else null) }
    var designError by remember(part.index) { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val webView = remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webView.value?.destroy()
            webView.value = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(tokens.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        t("artifact.label").uppercase(),
                        color = tokens.text3, fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp
                    )
                    Text(
                        part.title.ifBlank { t("artifact.untitled") },
                        color = tokens.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    Modifier
                        .clip(tokens.shape(9.dp))
                        .background(tokens.surface2)
                        .padding(2.dp)
                ) {
                    ArtifactTab(if (isDesign) t("design.editor") else t("artifact.preview"), tab == 0, tokens) { tab = 0 }
                    ArtifactTab(if (isDesign) t("design.source") else t("artifact.code"), tab == 1, tokens) { tab = 1 }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(tokens.shape(9.dp))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Close, contentDescription = t("artifact.close"),
                        tint = tokens.text2, modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (isDesign) {
                Box(Modifier.fillMaxWidth().weight(1f).background(tokens.surface)) {
                    if (tab == 0) {
                        val current = designProject
                        if (current != null) {
                            DesignEditor(
                                project = current,
                                tokens = tokens,
                                t = t,
                                onChange = { next ->
                                    designProject = next
                                    designError = ""
                                }
                            )
                        } else {
                            Text(
                                designError.ifEmpty { t("design.invalid") },
                                color = tokens.text2, fontSize = 12.5.sp,
                                modifier = Modifier.padding(20.dp)
                            )
                        }
                    } else {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        ) {
                            Text(
                                designProject?.let { Design.serialize(it) } ?: part.code,
                                color = tokens.text, fontSize = 12.sp, lineHeight = 17.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            } else Box(Modifier.fillMaxWidth().weight(1f).background(Color.White)) {
                if (tab == 0) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.setSupportMultipleWindows(false)
                                settings.javaScriptCanOpenWindowsAutomatically = false
                                settings.mediaPlaybackRequiresUserGesture = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                webViewClient = WebViewClient()
                                setBackgroundColor(AndroidColor.WHITE)
                                tag = part.code
                                loadDataWithBaseURL(
                                    null, Artifacts.document(part), "text/html", "UTF-8", null
                                )
                                webView.value = this
                            }
                        },
                        update = { view ->
                            if (view.tag != part.code) {
                                view.tag = part.code
                                view.loadDataWithBaseURL(
                                    null, Artifacts.document(part), "text/html", "UTF-8", null
                                )
                            }
                        }
                    )
                } else {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Text(
                            part.code,
                            color = tokens.text, fontSize = 12.sp, lineHeight = 17.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.surface2)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    if (isDesign) t("design.note") else t("artifact.sandbox"),
                    color = tokens.text3, fontSize = 10.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(tokens.shape(7.dp))
                        .background(tokens.surface)
                        .border(1.dp, tokens.line, tokens.shape(7.dp))
                        .clickable {
                            val source = if (isDesign) {
                                designProject?.let { Design.serialize(it) } ?: part.code
                            } else part.code
                            clipboard.setText(AnnotatedString(source))
                            copied = true
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (copied) t("artifact.copied") else t("artifact.copy"),
                        color = tokens.text2, fontSize = 11.sp, fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtifactTab(label: String, active: Boolean, tokens: Tokens, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(tokens.shape(7.dp))
            .background(if (active) tokens.surface else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) {
        Text(
            label,
            color = if (active) tokens.text else tokens.text2,
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
        )
    }
}
