package io.openharness.mobile.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.MessagePart
import io.openharness.mobile.widget.HarnessWidgetProvider
import io.openharness.mobile.widget.WidgetRenderer
import io.openharness.mobile.widget.WidgetSpec
import io.openharness.mobile.widget.WidgetStore
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * One generated home-screen widget in the conversation: a live preview and a
 * button that saves it and asks Android to place it on the home screen.
 */
@Composable
fun WidgetInline(part: MessagePart.Widget, tokens: Tokens, t: (String) -> String) {
    val context = LocalContext.current
    val spec = remember(part.spec, part.open) {
        if (part.open) null else WidgetSpec.parse(part.spec)
    }
    val preview = remember(part.spec, spec) {
        spec?.let { WidgetRenderer.renderPreview(context, it, 300f, 130f) }
    }
    // A module asked for the same widget name again ("change la couleur…") replaces
    // the saved design instead of creating a second one.
    val existing = remember(part.spec, spec) {
        spec?.let { WidgetStore.find(context, it.name) }
    }
    val placed = remember(part.spec, existing?.id) {
        existing != null && WidgetStore.bindings(context).containsValue(existing.id)
    }
    val update = existing != null && placed
    var saved by remember(part.spec) { mutableStateOf(false) }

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
                .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(tokens.shape(7.dp))
                    .background(tokens.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("layers"), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    part.title.ifBlank { t("widget.untitled") },
                    color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    t("widget.label"),
                    color = tokens.text3, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace
                )
            }
        }
        when {
            part.open -> Text(
                t("widget.generating"),
                color = tokens.text3, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
            )
            spec == null || preview == null -> Text(
                t("widget.invalid"),
                color = tokens.text3, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
            )
            else -> Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                Image(
                    bitmap = preview.asImageBitmap(),
                    contentDescription = part.title.ifBlank { t("widget.untitled") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(300f / 130f)
                        .clip(tokens.shape(10.dp))
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .clip(tokens.shape(8.dp))
                        .background(if (saved) tokens.accentSoft else tokens.accent)
                        .clickable(enabled = !saved) {
                            WidgetStore.install(context, spec.name, part.spec)
                            saved = true
                            if (update) {
                                HarnessWidgetProvider.refreshAll(context)
                                Toast.makeText(context, t("widget.updated"), Toast.LENGTH_SHORT).show()
                            } else {
                                val pinned = requestPin(context)
                                Toast.makeText(
                                    context,
                                    t(if (pinned) "widget.pinHint" else "widget.pinUnsupported"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        when {
                            saved -> if (update) t("widget.updatedDone") else t("widget.added")
                            update -> t("widget.update")
                            else -> t("widget.add")
                        },
                        color = if (saved) tokens.accent else tokens.accentInk,
                        fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/** Asks the launcher to pin the OpenHarness widget; the user confirms it. */
private fun requestPin(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    val manager = AppWidgetManager.getInstance(context)
    if (!manager.isRequestPinAppWidgetSupported) return false
    val provider = ComponentName(context, HarnessWidgetProvider::class.java)
    return runCatching { manager.requestPinAppWidget(provider, null, null) }.getOrDefault(false)
}
