package io.openharness.mobile.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a [WidgetSpec] into bitmaps. A widget with only a Lines block is one
 * bitmap; a widget with interactive blocks (field, counter, todo) uses
 * transparent bitmaps for each piece on top of a background bitmap, because
 * RemoteViews cannot host a custom view.
 */
object WidgetRenderer {
    private data class Row(val text: String, val line: WidgetLine)

    fun render(
        context: Context,
        spec: WidgetSpec,
        widthDp: Float,
        heightDp: Float,
        now: Long = System.currentTimeMillis()
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val shape = drawBackground(canvas, spec, width.toFloat(), height.toFloat(), density)
        canvas.save()
        canvas.clipPath(shape)
        drawBlocks(canvas, spec, width.toFloat(), height.toFloat(), density, now)
        canvas.restore()
        return bitmap
    }

    /** Background and border only, drawn behind the interactive blocks. */
    fun renderBackground(
        context: Context,
        spec: WidgetSpec,
        widthDp: Float,
        heightDp: Float
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawBackground(Canvas(bitmap), spec, width.toFloat(), height.toFloat(), density)
        return bitmap
    }

    /** Preview used in the chat and the picker; every block is drawn, todo uses samples. */
    fun renderPreview(
        context: Context,
        spec: WidgetSpec,
        widthDp: Float = 300f,
        heightDp: Float = 130f
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val shape = drawBackground(canvas, spec, width.toFloat(), height.toFloat(), density)
        canvas.save()
        canvas.clipPath(shape)
        drawBlocks(canvas, spec, width.toFloat(), height.toFloat(), density, System.currentTimeMillis())
        canvas.restore()
        return bitmap
    }

    /** Height needed by a lines block, in dp, including gaps between lines. */
    fun linesHeightDp(lines: List<WidgetLine>, now: Long = System.currentTimeMillis()): Float {
        val date = Date(now)
        val locale = Locale.getDefault()
        var total = 0f
        lines.forEachIndexed { index, line ->
            val text = lineText(line, date, locale)
            val count = if (line.type == "text") {
                max(1, text.split('\n').count { it.isNotBlank() })
            } else 1
            if (index > 0) total += line.gap
            total += line.size * 1.35f * count
        }
        return total.coerceAtLeast(18f)
    }

    /** Text-only bitmap placed at the top of a multi-block widget. */
    fun renderLines(
        context: Context,
        lines: List<WidgetLine>,
        align: String,
        widthDp: Float,
        heightDp: Float,
        now: Long = System.currentTimeMillis()
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (lines.isEmpty()) return bitmap
        drawRows(
            Canvas(bitmap), buildRows(lines, now), align, "top",
            0f, 0f, width.toFloat(), height.toFloat(), density
        )
        return bitmap
    }

    /** The tap-to-edit text box of a Field block. */
    fun renderField(
        context: Context,
        widthDp: Float,
        heightDp: Float,
        block: WidgetBlock.Field,
        value: String
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawFieldBox(Canvas(bitmap), 0f, 0f, width.toFloat(), height.toFloat(), density, block, value)
        return bitmap
    }

    /** Label + number between the - and + buttons of a Counter block. */
    fun renderCounter(
        context: Context,
        widthDp: Float,
        heightDp: Float,
        block: WidgetBlock.Counter,
        value: Int
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawCounterText(Canvas(bitmap), 0f, 0f, width.toFloat(), height.toFloat(), density, block, value)
        return bitmap
    }

    /** Transparent label bitmap for the todo header (custom font and size). */
    fun renderLabel(
        context: Context,
        text: String,
        color: Int,
        font: String,
        bold: Boolean,
        sizeSp: Float,
        widthDp: Float,
        heightDp: Float,
        align: String = "start"
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val width = max(1, (widthDp * density).toInt())
        val height = max(1, (heightDp * density).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (text.isBlank()) return bitmap
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            typeface = Typeface.create(family(font), if (bold) Typeface.BOLD else Typeface.NORMAL)
            textAlign = when (align) {
                "end" -> Paint.Align.RIGHT
                "center" -> Paint.Align.CENTER
                else -> Paint.Align.LEFT
            }
        }
        var size = sizeSp * density
        paint.textSize = size
        val maxWidth = width - 2f * density
        val measured = paint.measureText(text)
        if (measured > maxWidth && measured > 0f) {
            size *= maxWidth / measured
            paint.textSize = max(1f, size)
        }
        val fm = paint.fontMetrics
        val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
        val x = when (align) {
            "end" -> width - density
            "center" -> width / 2f
            else -> density
        }
        canvas.drawText(text, x, baseline, paint)
        return bitmap
    }

    /** Round +/- button bitmap for interactive widgets. */
    fun renderButton(context: Context, color: Int, symbol: String, sizeDp: Float = 30f): Bitmap {
        val density = context.resources.displayMetrics.density
        val px = max(1, (sizeDp * density).toInt())
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        drawRoundButton(Canvas(bitmap), px / 2f, px / 2f, px / 2f, color, symbol)
        return bitmap
    }

    private fun drawBackground(
        canvas: Canvas,
        spec: WidgetSpec,
        width: Float,
        height: Float,
        density: Float
    ): Path {
        val borderWidth = (spec.border?.width ?: 0f) * density
        val rect = RectF(borderWidth / 2f, borderWidth / 2f, width - borderWidth / 2f, height - borderWidth / 2f)
        val radius = min(spec.radius * density, min(rect.width(), rect.height()) / 2f)
        val shape = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }

        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val colors = spec.background.colors
        if (colors.size == 1) {
            fill.color = colors[0]
        } else {
            var x0 = rect.left
            var y0 = rect.top
            var x1 = rect.left
            var y1 = rect.bottom
            when (spec.background.direction) {
                "horizontal" -> {
                    x1 = rect.right
                    y1 = rect.top
                }
                "diagonal" -> {
                    x1 = rect.right
                    y1 = rect.bottom
                }
            }
            fill.shader = LinearGradient(x0, y0, x1, y1, colors.toIntArray(), null, Shader.TileMode.CLAMP)
        }
        canvas.drawPath(shape, fill)

        spec.border?.let {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = borderWidth
                color = it.color
            }
            canvas.drawPath(shape, stroke)
        }
        return shape
    }

    /** Draws every block of a spec on one canvas (preview and Lines-only widgets). */
    private fun drawBlocks(
        canvas: Canvas,
        spec: WidgetSpec,
        width: Float,
        height: Float,
        density: Float,
        now: Long
    ) {
        val pad = spec.padding * density
        val left = pad
        val top = pad
        val availWidth = max(1f, width - 2f * pad)
        val availHeight = max(1f, height - 2f * pad)
        val single = spec.blocks.singleOrNull()
        if (single is WidgetBlock.Lines) {
            drawRows(
                canvas, buildRows(single.lines, now), single.align, single.valign,
                left, top, availWidth, availHeight, density, maxScale = 2.2f
            )
            return
        }
        val gap = 5f * density
        var y = top
        for ((index, block) in spec.blocks.withIndex()) {
            if (index > 0) y += gap
            when (block) {
                is WidgetBlock.Lines -> {
                    val h = linesHeightDp(block.lines, now) * density
                    drawRows(
                        canvas, buildRows(block.lines, now), block.align, "top",
                        left, y, availWidth, h, density
                    )
                    y += h
                }
                is WidgetBlock.Field -> {
                    val h = 40f * density
                    drawFieldBox(canvas, left, y, availWidth, h, density, block, block.value)
                    y += h
                }
                is WidgetBlock.Counter -> {
                    val h = 30f * density
                    drawCounterRow(canvas, left, y, availWidth, h, density, block, block.number)
                    y += h
                }
                is WidgetBlock.Stopwatch -> {
                    val h = 34f * density
                    drawStopwatchSample(canvas, left, y, availWidth, h, density, block)
                    y += h
                }
                is WidgetBlock.Todo -> {
                    val remaining = max(1f, top + availHeight - y)
                    drawTodoSample(canvas, left, y, availWidth, remaining, density, spec, block)
                    y = top + availHeight
                }
            }
        }
    }

    private fun drawRows(
        canvas: Canvas,
        rows: List<Row>,
        align: String,
        valign: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        maxScale: Float = 1f
    ) {
        if (rows.isEmpty()) return
        val availableWidth = max(1f, width)
        val availableHeight = max(1f, height)

        fun paintFor(line: WidgetLine, scale: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = max(1f, line.size * density * scale)
            color = line.color
            typeface = Typeface.create(
                family(line.font),
                (if (line.bold) Typeface.BOLD else 0) or (if (line.italic) Typeface.ITALIC else 0)
            )
            letterSpacing = line.letterSpacing
            textAlign = when (align) {
                "start" -> Paint.Align.LEFT
                "end" -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            line.glow?.let {
                setShadowLayer(max(2f * density, textSize * 0.12f), 0f, 0f, it)
            }
        }

        // First pass at nominal size: shrink all lines together when the
        // design is too large for its box (resize, long text).
        var baseTotal = 0f
        var baseWidth = 0f
        rows.forEachIndexed { index, row ->
            val paint = paintFor(row.line, 1f)
            val fm = paint.fontMetrics
            if (index > 0) baseTotal += row.line.gap * density
            baseTotal += fm.descent - fm.ascent
            baseWidth = max(baseWidth, paint.measureText(row.text))
        }
        val fitHeight = availableHeight / baseTotal
        val fitWidth = if (baseWidth > availableWidth) availableWidth / baseWidth else maxScale
        val scale = min(fitHeight, fitWidth).coerceIn(0.35f, maxScale)

        val paints = rows.map { paintFor(it.line, scale) }
        val heights = paints.map { it.fontMetrics.let { fm -> fm.descent - fm.ascent } }
        var total = 0f
        rows.forEachIndexed { index, row ->
            if (index > 0) total += row.line.gap * density * scale
            total += heights[index]
        }

        var y = when (valign) {
            "top" -> top
            "bottom" -> top + height - total
            else -> top + (height - total) / 2f
        }
        val x = when (align) {
            "start" -> left
            "end" -> left + width
            else -> left + width / 2f
        }

        rows.forEachIndexed { index, row ->
            if (index > 0) y += row.line.gap * density * scale
            val paint = paints[index]
            canvas.drawText(row.text, x, y - paint.fontMetrics.ascent, paint)
            y += heights[index]
        }
    }

    private fun drawFieldBox(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        block: WidgetBlock.Field,
        value: String
    ) {
        if (width <= 4f || height <= 4f) return
        val rect = RectF(left, top, left + width, top + height)
        val radius = min(9f * density, height / 2f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(26, 255, 255, 255) }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1.2f * density)
            color = withAlpha(block.accentColor, 0.55f)
        }
        canvas.drawRoundRect(rect, radius, radius, stroke)

        val padX = 9f * density
        val maxWidth = max(1f, width - 2f * padX)
        val hasLabel = block.label.isNotBlank()
        val labelPaint = textPaint(block.font, block.textSize - 1f, withAlpha(block.color, 0.62f), false, false, density)
        val valuePaint = textPaint(block.font, block.textSize, block.color, false, false, density)
        val shown = value.replace('\n', ' ').ifBlank {
            block.placeholder.ifBlank { "…" }.replace('\n', ' ')
        }
        if (value.isBlank()) valuePaint.color = withAlpha(block.color, 0.42f)

        var baseline: Float
        if (hasLabel) {
            val labelBaseline = top + 8f * density - labelPaint.fontMetrics.ascent
            canvas.drawText(ellipsize(block.label, labelPaint, maxWidth), left + padX, labelBaseline, labelPaint)
            baseline = top + height - 8f * density - valuePaint.fontMetrics.descent
        } else {
            val fm = valuePaint.fontMetrics
            baseline = top + height / 2f - (fm.ascent + fm.descent) / 2f
        }
        canvas.drawText(ellipsize(shown, valuePaint, maxWidth), left + padX, baseline, valuePaint)
    }

    private fun drawCounterRow(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        block: WidgetBlock.Counter,
        value: Int
    ) {
        val radius = min(height / 2f, 14f * density)
        val centerY = top + height / 2f
        val minusX = left + radius + 2f * density
        val plusX = left + width - radius - 2f * density
        drawRoundButton(canvas, minusX, centerY, radius, block.accentColor, "−")
        drawRoundButton(canvas, plusX, centerY, radius, block.accentColor, "+")
        val textLeft = minusX + radius + 5f * density
        val textRight = plusX - radius - 5f * density
        drawCounterText(canvas, textLeft, top, max(1f, textRight - textLeft), height, density, block, value)
    }

    private fun drawCounterText(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        block: WidgetBlock.Counter,
        value: Int
    ) {
        if (width <= 2f) return
        val labelPaint = textPaint(block.font, block.textSize - 1f, withAlpha(block.color, 0.66f), false, false, density)
        val valuePaint = textPaint(block.font, block.textSize + 2f, block.color, true, false, density)
        val number = when {
            block.unit.isBlank() -> value.toString()
            block.unit == "%" -> "$value%"
            else -> "$value ${block.unit}"
        }
        val gap = 6f * density
        val labelShown = block.label.takeIf { it.isNotBlank() }?.let { ellipsize(it, labelPaint, width * 0.5f) }
        val labelWidth = if (labelShown != null) labelPaint.measureText(labelShown) else 0f
        val numberShown = ellipsize(number, valuePaint, max(1f, width - labelWidth - (if (labelWidth > 0f) gap else 0f)))
        val numberWidth = valuePaint.measureText(numberShown)
        val total = labelWidth + (if (labelWidth > 0f) gap else 0f) + numberWidth
        var x = left + (width - total).coerceAtLeast(0f) / 2f
        val fm = valuePaint.fontMetrics
        val baseline = top + height / 2f - (fm.ascent + fm.descent) / 2f
        if (labelShown != null) {
            canvas.drawText(labelShown, x, baseline, labelPaint)
            x += labelWidth + gap
        }
        canvas.drawText(numberShown, x, baseline, valuePaint)
    }

    private fun drawStopwatchSample(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        block: WidgetBlock.Stopwatch
    ) {
        val radius = min(height / 2f, 15f * density)
        val centerY = top + height / 2f
        drawRoundButton(canvas, left + radius + 2f * density, centerY, radius, block.accentColor, "▶")
        drawRoundButton(canvas, left + width - radius - 2f * density, centerY, radius, block.accentColor, "↺")
        val textLeft = left + 2f * radius + 9f * density
        val textRight = left + width - 2f * radius - 9f * density
        val textWidth = max(1f, textRight - textLeft)
        val paint = textPaint(block.font, block.textSize + 4f, block.color, true, false, density)
        paint.textAlign = Paint.Align.CENTER
        val text = (if (block.label.isNotBlank()) block.label + "  " else "") + "00:00"
        val fm = paint.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) / 2f
        canvas.drawText(ellipsize(text, paint, textWidth), textLeft + textWidth / 2f, baseline, paint)
    }

    private fun drawTodoSample(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        spec: WidgetSpec,
        block: WidgetBlock.Todo
    ) {
        var y = top
        val titlePaint = textPaint(block.font, block.textSize + 2f, block.titleColor, true, false, density)
        val title = block.title.ifBlank { spec.name }
        val titleH = titlePaint.fontMetrics.let { it.descent - it.ascent }
        if (titleH <= height) {
            canvas.drawText(ellipsize(title, titlePaint, width), left, y - titlePaint.fontMetrics.ascent, titlePaint)
        }
        y += titleH + 5f * density
        val itemPaint = textPaint(block.font, block.textSize, block.itemColor, false, false, density)
        val lineH = itemPaint.fontMetrics.let { it.descent - it.ascent }
        val samples = block.items.take(4).ifEmpty { listOf("…") }
        for (item in samples) {
            if (y + lineH > top + height) break
            val text = ellipsize("○  $item", itemPaint, width)
            canvas.drawText(text, left, y - itemPaint.fontMetrics.ascent, itemPaint)
            y += lineH + 3f * density
        }
    }

    private fun drawRoundButton(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        color: Int,
        symbol: String
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(cx, cy, radius, fill)
        val luminance = (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f
        val ink = if (luminance > 0.62f) Color.parseColor("#101418") else Color.WHITE
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = ink
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = radius * 1.24f
        }
        val fm = paint.fontMetrics
        canvas.drawText(symbol, cx, cy - (fm.ascent + fm.descent) / 2f, paint)
    }

    private fun buildRows(lines: List<WidgetLine>, now: Long): List<Row> {
        val rows = mutableListOf<Row>()
        val date = Date(now)
        val locale = Locale.getDefault()
        for (line in lines) {
            val text = lineText(line, date, locale)
            if (line.type == "text") {
                for (chunk in text.split('\n')) {
                    if (chunk.isNotBlank()) rows.add(Row(chunk, line))
                }
            } else if (text.isNotBlank()) {
                rows.add(Row(text, line))
            }
        }
        return rows
    }

    private fun lineText(line: WidgetLine, date: Date, locale: Locale): String = when (line.type) {
        "time" -> formatPattern(line.format.ifBlank { "HH:mm" }, "HH:mm", date, locale)
        "date" -> formatPattern(line.format.ifBlank { "EEE d MMM" }, "EEE d MMM", date, locale)
        else -> line.text.replace("\\n", "\n")
    }

    private fun textPaint(
        font: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean,
        italic: Boolean,
        density: Float
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = max(1f, sizeSp * density)
        this.color = color
        typeface = Typeface.create(
            family(font),
            (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
        )
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || text.isEmpty()) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidth) end--
        return text.substring(0, end) + ellipsis
    }

    private fun withAlpha(color: Int, factor: Float): Int = Color.argb(
        (Color.alpha(color) * factor).toInt().coerceIn(0, 255),
        Color.red(color),
        Color.green(color),
        Color.blue(color)
    )

    private fun formatPattern(pattern: String, fallback: String, date: Date, locale: Locale): String =
        runCatching { SimpleDateFormat(pattern, locale).format(date) }.getOrElse {
            runCatching { SimpleDateFormat(fallback, locale).format(date) }.getOrDefault("")
        }

    private fun family(name: String): String = when (name) {
        "light" -> "sans-serif-light"
        "condensed" -> "sans-serif-condensed"
        "serif" -> "serif"
        "mono" -> "monospace"
        "cursive" -> "cursive"
        else -> "sans-serif"
    }
}
