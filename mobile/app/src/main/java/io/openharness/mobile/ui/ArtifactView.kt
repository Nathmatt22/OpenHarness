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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import io.openharness.mobile.util.MessagePart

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
                is MessagePart.Artifact -> ArtifactCard(part, tokens, t) { onOpenArtifact(part) }
            }
        }
    }
}

@Composable
private fun ArtifactCard(
    part: MessagePart.Artifact,
    tokens: Tokens,
    t: (String) -> String,
    onOpen: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.surface)
            .border(1.dp, tokens.lineStrong, RoundedCornerShape(12.dp))
            .padding(11.dp)
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(tokens.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                HarnessIcons.of("code"), contentDescription = null,
                tint = tokens.accent, modifier = Modifier.size(16.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t("artifact.label").uppercase(),
                color = tokens.text3, fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp
            )
            Text(
                part.title.ifBlank { t("artifact.untitled") },
                color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${part.lang.uppercase()} · ${part.code.lines().size} ${t("artifact.lines")}",
                color = tokens.text3, fontSize = 10.sp, fontFamily = FontFamily.Monospace
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (part.open) tokens.surface2 else tokens.accent)
                .clickable(enabled = !part.open) { onOpen() }
                .padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                if (part.open) t("artifact.generating") else t("artifact.open"),
                color = if (part.open) tokens.text3 else tokens.accentInk,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
        }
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
    var tab by remember(part.index) { mutableStateOf(0) }
    var copied by remember(part.index) { mutableStateOf(false) }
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
                        .clip(RoundedCornerShape(9.dp))
                        .background(tokens.surface2)
                        .padding(2.dp)
                ) {
                    ArtifactTab(t("artifact.preview"), tab == 0, tokens) { tab = 0 }
                    ArtifactTab(t("artifact.code"), tab == 1, tokens) { tab = 1 }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Close, contentDescription = t("artifact.close"),
                        tint = tokens.text2, modifier = Modifier.size(16.dp)
                    )
                }
            }

            Box(Modifier.fillMaxWidth().weight(1f).background(Color.White)) {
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
                    t("artifact.sandbox"),
                    color = tokens.text3, fontSize = 10.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(tokens.surface)
                        .border(1.dp, tokens.line, RoundedCornerShape(7.dp))
                        .clickable {
                            clipboard.setText(AnnotatedString(part.code))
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
            .clip(RoundedCornerShape(7.dp))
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
