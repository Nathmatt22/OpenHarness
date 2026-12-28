package io.openharness.mobile.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.graphics.PathParser
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.Design
import io.openharness.mobile.util.DesignElement
import io.openharness.mobile.util.DesignProject
import java.io.File
import java.io.FileOutputStream
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape
import androidx.compose.ui.graphics.Shape

/**
 * First-level vector editor for ```ohdesign artifacts on Android, mirroring
 * the desktop editor (src/ui/DesignEditor.tsx): element list, select, drag or
 * type X/Y, change the fill colour, edit a text, delete, then export the
 * project (.ohdesign.json), SVG or transparent PNG through the Android share
 * sheet (save to Files, Drive, send to Canva…).
 *
 * NOTE (future photo editor): the editor works on the shared design model
 * (util/Design.kt). A raster/photo mode can add an `image` element type and
 * its own toolbar without changing this shell or the exporters.
 */

private const val DESIGN_MIME_PROJECT = "application/json"
private const val DESIGN_MIME_SVG = "image/svg+xml"
private const val DESIGN_MIME_PNG = "image/png"

private val presetColors = listOf(
    "#000000", "#ffffff", "#d97757", "#1f2937", "#4fd8bf",
    "#f4efe6", "#e11d48", "#2563eb", "#facc15", "#16a34a"
)

private val rgbRegex = Regex("^rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*(?:,\\s*([0-9.]+))?\\s*\\)$", RegexOption.IGNORE_CASE)

/** CSS colour → Android ARGB int, or null when the value is unknown. */
private fun parseColorInt(value: String?): Int? {
    if (value.isNullOrBlank()) return null
    val v = value.trim()
    if (v.equals("none", true) || v.equals("transparent", true)) return 0
    val rgb = rgbRegex.matchEntire(v)
    if (rgb != null) {
        val r = rgb.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val g = rgb.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val b = rgb.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val a = rgb.groupValues[4].toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
        return android.graphics.Color.argb((a * 255).toInt(), r, g, b)
    }
    return try {
        android.graphics.Color.parseColor(v)
    } catch (_: Exception) {
        null
    }
}

/** CSS colour → Android ARGB int. Supports #hex, rgb()/rgba() and named colours. */
fun designColorInt(value: String?, fallback: Int = 0xFF000000.toInt()): Int = parseColorInt(value) ?: fallback

fun designColor(value: String?, fallback: Color = Color.Black): Color {
    if (value.isNullOrBlank()) return fallback
    val argb = parseColorInt(value) ?: return fallback
    return Color(argb)
}

/** Rasterise the design on a transparent canvas (ARGB bitmap, no background fill). */
fun designToBitmap(project: DesignProject): Bitmap {
    val width = project.canvas.width.coerceAtLeast(1)
    val height = project.canvas.height.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    project.canvas.background?.let { canvas.drawColor(designColorInt(it)) }
    for (element in project.elements) drawElementOnCanvas(canvas, element)
    return bitmap
}

private fun paintFor(element: DesignElement, stroke: Boolean): Paint {
    val source = if (stroke) element.stroke else element.fill
    val base = designColorInt(source, if (stroke) 0 else 0xFF000000.toInt())
    val alpha = ((android.graphics.Color.alpha(base) * element.opacity) / 255f).toInt().coerceIn(0, 255)
    return Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = base
        this.alpha = alpha
        this.style = if (stroke) Paint.Style.STROKE else Paint.Style.FILL
        if (stroke) {
            this.strokeWidth = element.strokeWidth
            this.strokeCap = Paint.Cap.ROUND
            this.strokeJoin = Paint.Join.ROUND
        }
    }
}

private fun drawElementOnCanvas(canvas: AndroidCanvas, element: DesignElement) {
    when (element.type) {
        "rect" -> {
            canvas.drawRect(element.x, element.y, element.x + element.width, element.y + element.height, paintFor(element, false))
            if (hasStroke(element)) {
                canvas.drawRect(element.x, element.y, element.x + element.width, element.y + element.height, paintFor(element, true))
            }
        }
        "ellipse" -> {
            canvas.drawOval(element.x - element.rx, element.y - element.ry, element.x + element.rx, element.y + element.ry, paintFor(element, false))
            if (hasStroke(element)) {
                canvas.drawOval(element.x - element.rx, element.y - element.ry, element.x + element.rx, element.y + element.ry, paintFor(element, true))
            }
        }
        "path" -> {
            val path = parseAndroidPath(element.d) ?: return
            canvas.save()
            canvas.translate(element.x, element.y)
            if (!isNoPaint(element.fill)) canvas.drawPath(path, paintFor(element, false))
            if (hasStroke(element)) canvas.drawPath(path, paintFor(element, true))
            canvas.restore()
        }
        "text" -> {
            val paint = paintFor(element, false).apply {
                textSize = element.fontSize
                textAlign = when (element.textAnchor) {
                    "middle" -> Paint.Align.CENTER
                    "end" -> Paint.Align.RIGHT
                    else -> Paint.Align.LEFT
                }
                typeface = typefaceFor(element.fontFamily, element.fontWeight)
            }
            canvas.drawText(element.text, element.x, element.y, paint)
        }
    }
}

private fun parseAndroidPath(d: String): AndroidPath? =
    runCatching { PathParser.createPathFromPathData(d) }.getOrNull()

private fun typefaceFor(family: String, weight: Int): Typeface {
    val style = when {
        weight >= 700 -> Typeface.BOLD
        weight >= 500 -> Typeface.BOLD
        else -> Typeface.NORMAL
    }
    return Typeface.create(family.ifBlank { "sans-serif" }, style)
}

private fun isNoPaint(value: String?): Boolean =
    value.isNullOrBlank() || value.equals("none", true) || value.equals("transparent", true)

private fun hasStroke(element: DesignElement): Boolean =
    !isNoPaint(element.stroke) && element.stroke != "none" && element.strokeWidth > 0f

private fun composeFamily(family: String): FontFamily {
    val lower = family.lowercase()
    return when {
        "mono" in lower -> FontFamily.Monospace
        "serif" in lower && "sans" !in lower -> FontFamily.Serif
        else -> FontFamily.SansSerif
    }
}

/** Element bounding box in design coordinates, used for hit tests and selection. */
private fun elementBounds(element: DesignElement): FloatArray {
    return when (element.type) {
        "rect" -> floatArrayOf(element.x, element.y, element.x + element.width, element.y + element.height)
        "ellipse" -> floatArrayOf(element.x - element.rx, element.y - element.ry, element.x + element.rx, element.y + element.ry)
        "path" -> {
            val path = parseAndroidPath(element.d)
            if (path != null) {
                val bounds = android.graphics.RectF()
                path.computeBounds(bounds, true)
                floatArrayOf(
                    element.x + bounds.left, element.y + bounds.top,
                    element.x + bounds.right, element.y + bounds.bottom
                )
            } else {
                floatArrayOf(element.x, element.y, element.x, element.y)
            }
        }
        else -> {
            val width = element.text.length * element.fontSize * 0.58f
            val left = when (element.textAnchor) {
                "middle" -> element.x - width / 2
                "end" -> element.x - width
                else -> element.x
            }
            val top = element.y - element.fontSize * 0.85f
            floatArrayOf(left, top, left + width, element.y + element.fontSize * 0.25f)
        }
    }
}

private fun hitsElement(element: DesignElement, px: Float, py: Float): Boolean {
    val margin = maxOf(4f, element.strokeWidth)
    return when (element.type) {
        "ellipse" -> {
            val rx = element.rx + margin
            val ry = element.ry + margin
            if (rx <= 0f || ry <= 0f) return false
            val dx = (px - element.x) / rx
            val dy = (py - element.y) / ry
            dx * dx + dy * dy <= 1f
        }
        else -> {
            val b = elementBounds(element)
            px >= b[0] - margin && px <= b[2] + margin && py >= b[1] - margin && py <= b[3] + margin
        }
    }
}

private fun findElementAt(project: DesignProject, px: Float, py: Float): DesignElement? =
    project.elements.lastOrNull { hitsElement(it, px, py) }

private fun canvasScale(size: IntSize, project: DesignProject): Float =
    if (project.canvas.width > 0) size.width.toFloat() / project.canvas.width else 1f

private data class DragState(
    val id: String,
    val base: DesignProject,
    val dx: Float,
    val dy: Float
)

@Composable
fun DesignEditor(
    project: DesignProject,
    tokens: Tokens,
    t: (String) -> String,
    onChange: (DesignProject) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var selectedId by remember { mutableStateOf("") }
    var drag by remember { mutableStateOf<DragState?>(null) }
    var exportMessage by remember { mutableStateOf("") }
    val currentProject by rememberUpdatedState(project)
    val textMeasurer = rememberTextMeasurer()
    val selected = project.elements.firstOrNull { it.id == selectedId }
    val fieldShape = if (tokens.material) tokens.shape(14.dp) else tokens.shape(8.dp)
    val chipShape = if (tokens.material) tokens.shape(16.dp) else tokens.shape(8.dp)

    fun export(kind: String) {
        exportMessage = ""
        val current = currentProject
        val result = runCatching {
            val dir = File(context.cacheDir, "designs").apply { mkdirs() }
            val file: File
            val mime: String
            when (kind) {
                "project" -> {
                    file = File(dir, Design.fileName(current, "ohdesign.json"))
                    file.writeText(Design.serialize(current))
                    mime = DESIGN_MIME_PROJECT
                }
                "svg" -> {
                    file = File(dir, Design.fileName(current, "svg"))
                    file.writeText(Design.toSvg(current))
                    mime = DESIGN_MIME_SVG
                }
                else -> {
                    file = File(dir, Design.fileName(current, "png"))
                    val bitmap = designToBitmap(current)
                    FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                    bitmap.recycle()
                    mime = DESIGN_MIME_PNG
                }
            }
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, current.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, t("design.export")))
        }
        if (result.isFailure) exportMessage = t("design.exportError")
    }

    Column(modifier.fillMaxSize().background(tokens.surface)) {
        // Stage: checkerboard + drawing + touch selection/move.
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(if (tokens.material) tokens.surface2 else tokens.bg)
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .aspectRatio(project.canvas.width.toFloat() / project.canvas.height.coerceAtLeast(1).toFloat())
                    .clip(if (tokens.material) tokens.shape(16.dp) else tokens.shape(4.dp))
                    .background(Color(0xFFF2F2F2))
                    .border(1.dp, tokens.line, tokens.shape(4.dp))
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val scale = canvasScale(size, currentProject)
                            val hit = findElementAt(currentProject, offset.x / scale, offset.y / scale)
                            selectedId = hit?.id ?: ""
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val p = currentProject
                                val scale = canvasScale(size, p)
                                val hit = findElementAt(p, offset.x / scale, offset.y / scale)
                                selectedId = hit?.id ?: ""
                                drag = if (hit != null) DragState(hit.id, p, 0f, 0f) else null
                            },
                            onDragEnd = { drag = null },
                            onDragCancel = { drag = null },
                            onDrag = { change, amount ->
                                change.consume()
                                val state = drag ?: return@detectDragGestures
                                val scale = canvasScale(size, currentProject)
                                val dx = state.dx + amount.x / scale
                                val dy = state.dy + amount.y / scale
                                drag = state.copy(dx = dx, dy = dy)
                                onChange(Design.moveElement(state.base, state.id, dx, dy))
                            }
                        )
                    }
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val scale = canvasScale(IntSize(size.width.toInt(), size.height.toInt()), project)
                    val bg = project.canvas.background
                    if (bg != null) drawRect(designColor(bg), Offset.Zero, size)
                    for (element in project.elements) {
                        val alpha = element.opacity.coerceIn(0f, 1f)
                        when (element.type) {
                            "rect" -> {
                                val topLeft = Offset(element.x * scale, element.y * scale)
                                val shapeSize = Size(element.width * scale, element.height * scale)
                                if (!isNoPaint(element.fill)) {
                                    drawRect(designColor(element.fill).copy(alpha = alpha), topLeft, shapeSize)
                                }
                                if (hasStroke(element)) {
                                    drawRect(designColor(element.stroke).copy(alpha = alpha), topLeft, shapeSize, style = Stroke(element.strokeWidth * scale))
                                }
                            }
                            "ellipse" -> {
                                val topLeft = Offset((element.x - element.rx) * scale, (element.y - element.ry) * scale)
                                val shapeSize = Size(element.rx * 2f * scale, element.ry * 2f * scale)
                                if (!isNoPaint(element.fill)) {
                                    drawOval(designColor(element.fill).copy(alpha = alpha), topLeft, shapeSize)
                                }
                                if (hasStroke(element)) {
                                    drawOval(designColor(element.stroke).copy(alpha = alpha), topLeft, shapeSize, style = Stroke(element.strokeWidth * scale))
                                }
                            }
                            "path" -> {
                                val path = parseAndroidPath(element.d)
                                if (path != null) {
                                    withTransform({
                                        translate(element.x * scale, element.y * scale)
                                        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                                    }) {
                                        if (!isNoPaint(element.fill)) {
                                            drawPath(path.asComposePath(), designColor(element.fill).copy(alpha = alpha))
                                        }
                                        if (hasStroke(element)) {
                                            drawPath(path.asComposePath(), designColor(element.stroke).copy(alpha = alpha), style = Stroke(element.strokeWidth))
                                        }
                                    }
                                }
                            }
                            "text" -> {
                                val style = TextStyle(
                                    color = designColor(element.fill).copy(alpha = alpha),
                                    fontSize = (element.fontSize * scale).toSp(),
                                    fontWeight = FontWeight(element.fontWeight),
                                    fontFamily = composeFamily(element.fontFamily)
                                )
                                val layout = textMeasurer.measure(element.text, style, maxLines = 1)
                                val width = layout.size.width
                                val left = when (element.textAnchor) {
                                    "middle" -> element.x * scale - width / 2f
                                    "end" -> element.x * scale - width
                                    else -> element.x * scale
                                }
                                drawText(
                                    textLayoutResult = layout,
                                    topLeft = Offset(left, element.y * scale - layout.firstBaseline)
                                )
                            }
                        }
                    }
                    val chosen = project.elements.firstOrNull { it.id == selectedId }
                    if (chosen != null) {
                        val margin = 4f
                        val b = elementBounds(chosen)
                        drawRect(
                            color = tokens.accent,
                            topLeft = Offset((b[0] - margin) * scale, (b[1] - margin) * scale),
                            size = Size((b[2] - b[0] + margin * 2) * scale, (b[3] - b[1] + margin * 2) * scale),
                            style = Stroke(
                                width = 2f * density,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f * density, 5f * density))
                            )
                        )
                    }
                }
            }
        }

        // Controls: exports, element list, inspector.
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .verticalScroll(rememberScrollState())
                .background(tokens.surface2)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DesignAction(t("design.exportProject"), tokens, chipShape) { export("project") }
                DesignAction(t("design.exportSvg"), tokens, chipShape) { export("svg") }
                DesignAction(t("design.exportPng"), tokens, chipShape) { export("png") }
            }
            if (exportMessage.isNotEmpty()) {
                Text(exportMessage, color = tokens.danger, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "${t("design.elements")} · ${project.elements.size}",
                color = tokens.text3, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                project.elements.forEach { element ->
                    val active = element.id == selectedId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(chipShape)
                            .background(if (active) tokens.accentSoft else tokens.surface)
                            .border(1.dp, if (active) tokens.accent else tokens.line, chipShape)
                            .clickable { selectedId = element.id }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .clip(tokens.circleShape)
                                .background(if (isNoPaint(element.fill)) tokens.surface3 else designColor(element.fill, tokens.text))
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            Design.elementLabel(element),
                            color = if (active) tokens.text else tokens.text2,
                            fontSize = 11.sp, maxLines = 1
                        )
                    }
                }
                if (project.elements.isEmpty()) {
                    Text(t("design.empty"), color = tokens.text3, fontSize = 11.sp)
                }
            }

            if (selected != null) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DesignNumberField("X", selected.x, tokens, fieldShape) { value ->
                        onChange(Design.updateElement(project, selected.id) { it.copy(x = value) })
                    }
                    DesignNumberField("Y", selected.y, tokens, fieldShape) { value ->
                        onChange(Design.updateElement(project, selected.id) { it.copy(y = value) })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    presetColors.forEach { hex ->
                        val active = selected.fill.equals(hex, true)
                        Box(
                            Modifier
                                .size(24.dp)
                                .clip(tokens.circleShape)
                                .background(designColor(hex))
                                .border(if (active) 2.dp else 1.dp, if (active) tokens.accent else tokens.lineStrong, tokens.circleShape)
                                .clickable {
                                    onChange(Design.updateElement(project, selected.id) { it.copy(fill = hex) })
                                }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("design.hex"), color = tokens.text2, fontSize = 11.sp, modifier = Modifier.width(64.dp))
                    DesignHexField(selected.id, selected.fill, tokens, fieldShape, Modifier.weight(1f)) { value ->
                        val safe = Design.safeColor(value, "")
                        if (safe.isNotEmpty()) {
                            onChange(Design.updateElement(project, selected.id) { it.copy(fill = safe) })
                        }
                    }
                }
                if (selected.type == "text") {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(t("design.text"), color = tokens.text2, fontSize = 11.sp, modifier = Modifier.width(64.dp))
                        DesignTextField(selected.id, selected.text, tokens, fieldShape, Modifier.weight(1f)) { value ->
                            onChange(Design.updateElement(project, selected.id) { it.copy(text = value.take(240)) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(t("design.fontSize"), color = tokens.text2, fontSize = 11.sp, modifier = Modifier.width(64.dp))
                        DesignNumberField("", selected.fontSize, tokens, fieldShape, Modifier.width(90.dp)) { value ->
                            onChange(Design.updateElement(project, selected.id) { it.copy(fontSize = value.coerceIn(1f, 1000f)) })
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                DesignAction(
                    t("design.delete"), tokens, chipShape, danger = true, modifier = Modifier
                ) {
                    selectedId = ""
                    onChange(Design.removeElement(project, selected.id))
                }
            }
        }
    }
}

@Composable
private fun DesignAction(
    label: String,
    tokens: Tokens,
    shape: Shape,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier
            .clip(shape)
            .background(tokens.surface)
            .border(1.dp, tokens.lineStrong, shape)
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (danger) tokens.danger else tokens.text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun DesignInput(
    value: String,
    onValue: (String) -> Unit,
    tokens: Tokens,
    shape: Shape,
    modifier: Modifier = Modifier
) {
    BasicTextField(
        value = value,
        onValueChange = onValue,
        singleLine = true,
        textStyle = TextStyle(color = tokens.text, fontSize = 12.sp),
        cursorBrush = SolidColor(tokens.accent),
        modifier = modifier
            .clip(shape)
            .background(tokens.surface)
            .border(1.dp, tokens.lineStrong, shape)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    )
}

@Composable
private fun DesignNumberField(
    label: String,
    value: Float,
    tokens: Tokens,
    shape: Shape,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit
) {
    fun display(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
    var text by remember(value) { mutableStateOf(display(value)) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
    ) {
        if (label.isNotEmpty()) {
            Text(label, color = tokens.text2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        DesignInput(
            value = text,
            onValue = { next ->
                text = next
                next.toFloatOrNull()?.let { onChange(it) }
            },
            tokens = tokens,
            shape = shape,
            modifier = Modifier.width(84.dp)
        )
    }
}

@Composable
private fun DesignHexField(
    elementId: String,
    fill: String,
    tokens: Tokens,
    shape: Shape,
    modifier: Modifier = Modifier,
    onColor: (String) -> Unit
) {
    var text by remember(elementId, fill) { mutableStateOf(fill) }
    DesignInput(
        value = text,
        onValue = { next ->
            text = next
            onColor(next.trim())
        },
        tokens = tokens,
        shape = shape,
        modifier = modifier
    )
}

@Composable
private fun DesignTextField(
    elementId: String,
    textValue: String,
    tokens: Tokens,
    shape: Shape,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit
) {
    var text by remember(elementId) { mutableStateOf(textValue) }
    DesignInput(
        value = text,
        onValue = { next ->
            text = next
            onChange(next)
        },
        tokens = tokens,
        shape = shape,
        modifier = modifier
    )
}
