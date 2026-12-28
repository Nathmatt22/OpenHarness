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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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

    /** Total bitmap memory allowed for one animated widget loop. */
    const val MAX_FRAME_BYTES = 8L * 1024 * 1024

    /** Number of frames that fit the bitmap budget for the rendered size. */
    fun frameCount(widthPx: Int, heightPx: Int, desired: Int): Int {
        if (desired <= 1) return 1
        val frameBytes = widthPx.toLong() * heightPx.toLong() * 4L
        if (frameBytes <= 0L) return desired
        return max(1, min(desired, (MAX_FRAME_BYTES / frameBytes).toInt()))
    }

    /** Height needed by a lines block, in dp, including gaps between lines. */
    fun linesHeightDp(lines: List<WidgetLine>, now: Long = System.currentTimeMillis()): Float {
        if (lines.isEmpty()) return 0f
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

    /** Number of frames in one loop of an animation preset. */
    fun animationFrames(preset: String): Int = if (preset == "blink") 8 else 12

    /**
     * Pre-rendered frames of an animation block, ready to be flipped by the
     * launcher's native ViewFlipper. The pixel density is capped so a loop
     * stays small in memory (about 1 to 2 MB for a 300 dp wide widget).
     */
    fun renderAnimationFrames(
        context: Context,
        block: WidgetBlock.Animation,
        widthDp: Float,
        heightDp: Float
    ): List<Bitmap> {
        val density = context.resources.displayMetrics.density
        val renderDensity = min(density, 420f / max(1f, widthDp))
        val width = max(1, (widthDp * renderDensity).toInt())
        val height = max(1, (heightDp * renderDensity).toInt())
        val count = frameCount(width, height, animationFrames(block.preset))
        return (0 until count).map { index ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            drawAnimationFrame(
                Canvas(bitmap), 0f, 0f, width.toFloat(), height.toFloat(),
                renderDensity, block, index / count.toFloat()
            )
            bitmap
        }
    }

    /** True when a canvas block has several frames and at least one animated shape. */
    fun canvasIsAnimated(block: WidgetBlock.Canvas): Boolean =
        block.frames > 1 && block.shapes.any { it.anims.isNotEmpty() }

    /**
     * Pre-rendered frames of a canvas block. A canvas without animation gives
     * a single still frame.
     */
    fun renderCanvasFrames(
        context: Context,
        block: WidgetBlock.Canvas,
        widthDp: Float,
        heightDp: Float
    ): List<Bitmap> {
        val density = context.resources.displayMetrics.density
        val renderDensity = min(density, 420f / max(1f, widthDp))
        val width = max(1, (widthDp * renderDensity).toInt())
        val height = max(1, (heightDp * renderDensity).toInt())
        val desired = if (canvasIsAnimated(block)) block.frames else 1
        val count = frameCount(width, height, desired)
        return (0 until count).map { index ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            drawCanvasFrame(
                Canvas(bitmap), 0f, 0f, width.toFloat(), height.toFloat(),
                block, if (count <= 1) 0f else index / count.toFloat()
            )
            bitmap
        }
    }

    /** One still frame, used on Android 7–11 where the widget cannot flip. */
    fun renderAnimationStill(
        context: Context,
        block: WidgetBlock.Animation,
        widthDp: Float,
        heightDp: Float
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val renderDensity = min(density, 420f / max(1f, widthDp))
        val width = max(1, (widthDp * renderDensity).toInt())
        val height = max(1, (heightDp * renderDensity).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawAnimationFrame(
            Canvas(bitmap), 0f, 0f, width.toFloat(), height.toFloat(),
            renderDensity, block, 0.25f
        )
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
                is WidgetBlock.Animation -> {
                    val h = block.height * density
                    drawAnimationFrame(canvas, left, y, availWidth, h, density, block, 0.25f)
                    y += h
                }
                is WidgetBlock.Canvas -> {
                    val h = block.height * density
                    drawCanvasFrame(canvas, left, y, availWidth, h, block, 0.25f)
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

    private fun drawAnimationFrame(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        density: Float,
        block: WidgetBlock.Animation,
        phase: Float
    ) {
        if (width <= 2f || height <= 2f) return
        val twoPi = (Math.PI * 2.0).toFloat()
        val theta = phase * twoPi
        val cx = left + width / 2f
        val cy = top + height / 2f
        val main = block.color
        val accent = block.accentColor
        val label = block.text.trim()
        when (block.preset) {
            "wave" -> {
                val bars = 7
                val gap = width * 0.02f
                val barWidth = ((width * 0.86f) - gap * (bars - 1)) / bars
                val startX = cx - (barWidth * bars + gap * (bars - 1)) / 2f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                for (i in 0 until bars) {
                    val level = 0.22f + 0.7f * abs(sin(theta + i * 0.85f))
                    val barHeight = max(barWidth, height * 0.82f * level)
                    val x = startX + i * (barWidth + gap)
                    val rect = RectF(x, cy - barHeight / 2f, x + barWidth, cy + barHeight / 2f)
                    paint.color = if (i % 2 == 0) accent else main
                    canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, paint)
                }
            }
            "spinner" -> {
                val radius = min(width, height) * 0.34f
                val stroke = max(2f, min(width, height) * 0.12f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke
                    strokeCap = Paint.Cap.ROUND
                }
                val rect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                paint.color = withAlpha(main, 0.2f)
                canvas.drawArc(rect, 0f, 360f, false, paint)
                paint.color = accent
                canvas.drawArc(rect, phase * 360f - 90f, 250f, false, paint)
            }
            "progress" -> {
                val trackH = max(6f * density, height * 0.22f)
                val side = width * 0.07f
                val leftX = left + side
                val trackW = width - 2f * side
                val radius = trackH / 2f
                val rect = RectF(leftX, cy - trackH / 2f, leftX + trackW, cy + trackH / 2f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.color = withAlpha(main, 0.18f)
                canvas.drawRoundRect(rect, radius, radius, paint)
                val segW = max(trackH, trackW * 0.34f)
                val segLeft = leftX - segW + (trackW + segW) * phase
                canvas.save()
                canvas.clipPath(Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) })
                paint.color = accent
                canvas.drawRoundRect(
                    RectF(segLeft, cy - trackH / 2f, segLeft + segW, cy + trackH / 2f),
                    radius, radius, paint
                )
                canvas.restore()
            }
            "dots" -> {
                val dot = max(3f, min(height * 0.2f, width * 0.08f))
                val spacing = dot * 2.6f
                val startX = cx - spacing
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                for (i in 0 until 3) {
                    val wavePhase = theta - i * 0.9f
                    val lift = max(0f, sin(wavePhase)) * height * 0.18f
                    val alpha = 0.55f + 0.45f * max(0f, sin(wavePhase))
                    paint.color = withAlpha(if (i == 1) main else accent, alpha)
                    canvas.drawCircle(startX + i * spacing, cy - lift, dot, paint)
                }
            }
            "heartbeat" -> {
                val beat = when {
                    phase < 0.12f -> sin(phase / 0.12f * Math.PI).toFloat()
                    phase < 0.24f -> sin((phase - 0.12f) / 0.12f * Math.PI).toFloat() * 0.7f
                    phase < 0.8f -> -0.1f * sin((phase - 0.24f) / 0.56f * Math.PI).toFloat()
                    else -> 0f
                }
                val base = min(height * 0.58f, width * 0.24f)
                val size = base * (0.92f + 0.16f * beat)
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, 0.28f) }
                canvas.drawPath(heartPath(cx, cy, size * 1.22f), glow)
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = main }
                canvas.drawPath(heartPath(cx, cy, size), fill)
            }
            "sparkle" -> {
                val text = label.ifBlank { "✨" }
                drawAnimText(canvas, text, cx, cy, width * 0.86f, density, block, main, 1f, 1f, accent)
                val spots = listOf(
                    Triple(0.1f, 0.28f, 0f), Triple(0.2f, 0.76f, 1.4f),
                    Triple(0.84f, 0.24f, 2.3f), Triple(0.9f, 0.72f, 3.6f),
                    Triple(0.5f, 0.12f, 4.7f)
                )
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                for ((fx, fy, offset) in spots) {
                    val twinkle = 0.5f + 0.5f * sin(theta * 2f + offset)
                    val radius = min(width, height) * 0.1f * (0.35f + 0.85f * twinkle)
                    paint.color = withAlpha(accent, 0.35f + 0.65f * twinkle)
                    val px = left + fx * width
                    val py = top + fy * height
                    canvas.drawPath(sparklePath(px, py, radius), paint)
                }
            }
            "rainbow" -> {
                val text = label.ifBlank { "●" }
                val hue = (phase * 360f) % 360f
                val color = Color.HSVToColor(floatArrayOf(hue, 0.72f, 1f))
                drawAnimText(canvas, text, cx, cy, width * 0.9f, density, block, color, 1f, 1f, color)
            }
            "blink" -> {
                val alpha = 0.15f + 0.85f * ((sin(theta) + 1f) / 2f)
                if (label.isBlank()) {
                    val dot = min(width, height) * 0.26f
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, alpha) }
                    canvas.drawCircle(cx, cy, dot, paint)
                } else {
                    drawAnimText(canvas, label, cx, cy, width * 0.9f, density, block, main, alpha, 1f, accent)
                }
            }
            "bounce" -> {
                val text = label.ifBlank { "●" }
                val lift = abs(sin(theta)) * height * 0.16f
                val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, 0.25f) }
                val shadowW = min(width * 0.18f, height * 0.5f) * (1f - lift / (height * 0.9f))
                canvas.drawOval(RectF(cx - shadowW, top + height * 0.86f, cx + shadowW, top + height * 0.94f), shadow)
                drawAnimText(canvas, text, cx, cy - lift, width * 0.88f, density, block, main, 1f, 1f, accent)
            }
            else -> {
                val wave = 0.5f + 0.5f * sin(theta)
                if (label.isBlank()) {
                    val base = min(width, height) * 0.26f
                    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, 0.25f) }
                    canvas.drawCircle(cx, cy, base * (1.05f + 0.55f * wave), glow)
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
                    canvas.drawCircle(cx, cy, base * (0.82f + 0.22f * wave), fill)
                } else {
                    drawAnimText(canvas, label, cx, cy, width * 0.9f, density, block, main, 1f, 0.88f + 0.22f * wave, accent)
                }
            }
        }
    }

    private fun drawCanvasFrame(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        block: WidgetBlock.Canvas,
        phase: Float
    ) {
        if (width <= 2f || height <= 2f) return
        val boxW = block.boxWidth.coerceAtLeast(1f)
        val boxH = block.boxHeight.coerceAtLeast(1f)
        val fit = min(width / boxW, height / boxH)
        canvas.save()
        canvas.translate(left + (width - boxW * fit) / 2f, top + (height - boxH * fit) / 2f)
        canvas.scale(fit, fit)
        for (shape in block.shapes) drawCanvasShape(canvas, shape, boxW, boxH, phase)
        canvas.restore()
    }

    private fun sampleKeyframes(stops: List<Pair<Float, Float>>, phase: Float): Float {
        if (stops.isEmpty()) return 0f
        if (stops.size == 1) return stops[0].second
        if (phase <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val t1 = stops[i].first
            if (phase <= t1) {
                val (t0, v0) = stops[i - 1]
                val v1 = stops[i].second
                val span = t1 - t0
                return if (span <= 0f) v1 else v0 + (v1 - v0) * ((phase - t0) / span)
            }
        }
        return stops.last().second
    }

    private fun shiftColor(color: Int, hueDegrees: Float, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha).toInt().coerceIn(0, 255)
        if (hueDegrees == 0f) {
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }
        val hsv = FloatArray(3)
        Color.RGBToHSV(Color.red(color), Color.green(color), Color.blue(color), hsv)
        hsv[0] = (hsv[0] + hueDegrees) % 360f
        return Color.HSVToColor(a, hsv)
    }

    private fun drawCanvasShape(
        canvas: Canvas,
        shape: CanvasShape,
        boxW: Float,
        boxH: Float,
        phase: Float
    ) {
        val v = shape.values.toMutableMap()
        for ((key, stops) in shape.anims) {
            v[key] = sampleKeyframes(stops, phase)
        }
        val dx = v["dx"] ?: 0f
        val dy = v["dy"] ?: 0f
        val rotation = v["rot"] ?: v["rotation"] ?: 0f
        val scaleValue = (v["s"] ?: v["scale"] ?: 1f).coerceAtLeast(0.01f)
        val fade = (v["fade"] ?: 1f).coerceIn(0f, 1f)
        val hue = v["hue"] ?: 0f
        val alpha = ((v["alpha"] ?: 1f).coerceIn(0f, 1f)) * fade

        val pivotX = when (shape.shape) {
            "line" -> ((v["x1"] ?: 0f) + (v["x2"] ?: 0f)) / 2f
            "path" -> v["x"] ?: (boxW / 2f)
            "rect", "roundrect", "oval" -> v["x"] ?: (boxW / 2f)
            else -> v["x"] ?: (boxW / 2f)
        }
        val pivotY = when (shape.shape) {
            "line" -> ((v["y1"] ?: 0f) + (v["y2"] ?: 0f)) / 2f
            "path" -> v["y"] ?: (boxH / 2f)
            else -> v["y"] ?: (boxH / 2f)
        }

        canvas.save()
        canvas.translate(pivotX + dx, pivotY + dy)
        if (rotation != 0f) canvas.rotate(rotation)
        if (scaleValue != 1f) canvas.scale(scaleValue, scaleValue)
        canvas.translate(-pivotX, -pivotY)

        val fillColor = shape.color?.let { shiftColor(it, hue, alpha) }
        val strokeColor = (shape.stroke ?: if (shape.shape == "line" || shape.shape == "arc") shape.color else null)
            ?.let { shiftColor(it, hue, alpha) }
        val strokeWidth = (v["strokeWidth"] ?: shape.strokeWidth).coerceAtLeast(0f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (shape.shape) {
            "circle" -> {
                val x = v["x"] ?: (boxW / 2f)
                val y = v["y"] ?: (boxH / 2f)
                val r = (v["r"] ?: 10f).coerceAtLeast(0f)
                if (fillColor != null) {
                    fillPaint.color = fillColor
                    canvas.drawCircle(x, y, r, fillPaint)
                }
                if (strokeColor != null && strokeWidth > 0f) {
                    strokePaint.color = strokeColor
                    strokePaint.strokeWidth = strokeWidth
                    canvas.drawCircle(x, y, r, strokePaint)
                }
            }
            "oval" -> {
                val x = v["x"] ?: (boxW / 2f)
                val y = v["y"] ?: (boxH / 2f)
                val w = (v["w"] ?: 20f).coerceAtLeast(0f)
                val h = (v["h"] ?: 12f).coerceAtLeast(0f)
                val rect = RectF(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
                if (fillColor != null) {
                    fillPaint.color = fillColor
                    canvas.drawOval(rect, fillPaint)
                }
                if (strokeColor != null && strokeWidth > 0f) {
                    strokePaint.color = strokeColor
                    strokePaint.strokeWidth = strokeWidth
                    canvas.drawOval(rect, strokePaint)
                }
            }
            "line" -> {
                val x1 = v["x1"] ?: 0f
                val y1 = v["y1"] ?: 0f
                val x2 = v["x2"] ?: boxW
                val y2 = v["y2"] ?: 0f
                val lineColor = strokeColor ?: fillColor
                if (lineColor != null) {
                    strokePaint.color = lineColor
                    strokePaint.strokeWidth = max(0.5f, strokeWidth)
                    canvas.drawLine(x1, y1, x2, y2, strokePaint)
                }
            }
            "arc" -> {
                val x = v["x"] ?: (boxW / 2f)
                val y = v["y"] ?: (boxH / 2f)
                val r = (v["r"] ?: 10f).coerceAtLeast(0f)
                val start = v["start"] ?: 0f
                val sweep = v["sweep"] ?: 90f
                val arcColor = strokeColor ?: fillColor
                if (arcColor != null) {
                    strokePaint.color = arcColor
                    strokePaint.strokeWidth = max(0.5f, strokeWidth)
                    val rect = RectF(x - r, y - r, x + r, y + r)
                    canvas.drawArc(rect, start, sweep, false, strokePaint)
                }
            }
            "text" -> {
                val text = shape.text
                if (text.isNotEmpty()) {
                    val x = v["x"] ?: (boxW / 2f)
                    val y = v["y"] ?: (boxH / 2f)
                    val size = (v["size"] ?: 12f).coerceAtLeast(0.5f)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = fillColor ?: Color.WHITE
                        textSize = size
                        typeface = Typeface.create(
                            family(shape.font),
                            (if (shape.bold) Typeface.BOLD else 0) or
                                (if (shape.italic) Typeface.ITALIC else 0)
                        )
                        textAlign = when (shape.align) {
                            "start" -> Paint.Align.LEFT
                            "end" -> Paint.Align.RIGHT
                            else -> Paint.Align.CENTER
                        }
                    }
                    val fm = paint.fontMetrics
                    val baseline = y - (fm.ascent + fm.descent) / 2f
                    canvas.drawText(text, x, baseline, paint)
                }
            }
            "path" -> {
                val path = buildCanvasPath(shape)
                if (path != null) {
                    if (fillColor != null && shape.closed) {
                        fillPaint.color = fillColor
                        canvas.drawPath(path, fillPaint)
                    }
                    val outline = strokeColor ?: if (!shape.closed) fillColor else null
                    if (outline != null && strokeWidth > 0f) {
                        strokePaint.color = outline
                        strokePaint.strokeWidth = strokeWidth
                        canvas.drawPath(path, strokePaint)
                    }
                }
            }
            else -> {
                val x = v["x"] ?: (boxW / 2f)
                val y = v["y"] ?: (boxH / 2f)
                val w = (v["w"] ?: v["width"] ?: 20f).coerceAtLeast(0f)
                val h = (v["h"] ?: v["height"] ?: 12f).coerceAtLeast(0f)
                val rect = RectF(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
                val radius = (v["radius"] ?: v["corner"]
                    ?: if (shape.shape == "roundrect") min(w, h) * 0.2f else 0f).coerceAtLeast(0f)
                val r = min(radius, min(w, h) / 2f)
                if (fillColor != null) {
                    fillPaint.color = fillColor
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                if (strokeColor != null && strokeWidth > 0f) {
                    strokePaint.color = strokeColor
                    strokePaint.strokeWidth = strokeWidth
                    canvas.drawRoundRect(rect, r, r, strokePaint)
                }
            }
        }
        canvas.restore()
    }

    private fun buildCanvasPath(shape: CanvasShape): Path? {
        if (shape.points.isNotEmpty()) {
            val path = Path()
            shape.points.forEachIndexed { index, (x, y) ->
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (shape.closed) path.close()
            return path
        }
        if (shape.pathData.isBlank()) return null
        val tokens = Regex("[a-zA-Z]|[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")
            .findAll(shape.pathData).map { it.value }.toList()
        val path = Path()
        var i = 0
        var cmd = 'M'
        var cx = 0f
        var cy = 0f
        var sx = 0f
        var sy = 0f
        fun isCommand(token: String?): Boolean = token != null && token.length == 1 && token[0].isLetter()
        fun num(): Float = tokens.getOrNull(i++)?.toFloatOrNull() ?: 0f
        while (i < tokens.size) {
            val token = tokens[i]
            if (isCommand(token)) {
                cmd = token[0]
                i++
                if (cmd == 'Z' || cmd == 'z') {
                    path.close()
                    cx = sx
                    cy = sy
                    continue
                }
            }
            if (i >= tokens.size || isCommand(tokens.getOrNull(i))) continue
            when (cmd) {
                'M' -> {
                    cx = num(); cy = num(); path.moveTo(cx, cy); sx = cx; sy = cy; cmd = 'L'
                }
                'm' -> {
                    cx += num(); cy += num(); path.moveTo(cx, cy); sx = cx; sy = cy; cmd = 'l'
                }
                'L' -> {
                    cx = num(); cy = num(); path.lineTo(cx, cy)
                }
                'l' -> {
                    cx += num(); cy += num(); path.lineTo(cx, cy)
                }
                'H' -> {
                    cx = num(); path.lineTo(cx, cy)
                }
                'h' -> {
                    cx += num(); path.lineTo(cx, cy)
                }
                'V' -> {
                    cy = num(); path.lineTo(cx, cy)
                }
                'v' -> {
                    cy += num(); path.lineTo(cx, cy)
                }
                'C' -> {
                    val x1 = num(); val y1 = num(); val x2 = num(); val y2 = num()
                    val x = num(); val y = num()
                    path.cubicTo(x1, y1, x2, y2, x, y); cx = x; cy = y
                }
                'c' -> {
                    val x1 = cx + num(); val y1 = cy + num(); val x2 = cx + num(); val y2 = cy + num()
                    val x = cx + num(); val y = cy + num()
                    path.cubicTo(x1, y1, x2, y2, x, y); cx = x; cy = y
                }
                'Q' -> {
                    val x1 = num(); val y1 = num(); val x = num(); val y = num()
                    path.quadTo(x1, y1, x, y); cx = x; cy = y
                }
                'q' -> {
                    val x1 = cx + num(); val y1 = cy + num(); val x = cx + num(); val y = cy + num()
                    path.quadTo(x1, y1, x, y); cx = x; cy = y
                }
                else -> {
                    i++
                }
            }
        }
        return path
    }

    private fun drawAnimText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        maxWidth: Float,
        density: Float,
        block: WidgetBlock.Animation,
        color: Int,
        alpha: Float,
        scale: Float,
        glow: Int
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(family(block.font), Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        var size = max(1f, block.textSize * density * scale)
        paint.textSize = size
        val measured = paint.measureText(text)
        if (measured > maxWidth && measured > 0f) {
            size *= maxWidth / measured
            paint.textSize = max(1f, size)
        }
        val fm = paint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        paint.color = withAlpha(glow, 0.45f * alpha.coerceIn(0f, 1f))
        canvas.drawText(text, cx + 1.5f * density, baseline, paint)
        paint.color = withAlpha(color, alpha.coerceIn(0f, 1f))
        canvas.drawText(text, cx, baseline, paint)
    }

    private fun heartPath(cx: Float, cy: Float, size: Float): Path = Path().apply {
        moveTo(cx, cy + 0.42f * size)
        cubicTo(
            cx - 0.75f * size, cy - 0.05f * size,
            cx - 0.42f * size, cy - 0.58f * size,
            cx, cy - 0.25f * size
        )
        cubicTo(
            cx + 0.42f * size, cy - 0.58f * size,
            cx + 0.75f * size, cy - 0.05f * size,
            cx, cy + 0.42f * size
        )
        close()
    }

    private fun sparklePath(cx: Float, cy: Float, radius: Float): Path = Path().apply {
        moveTo(cx, cy - radius)
        quadTo(cx, cy, cx + radius, cy)
        quadTo(cx, cy, cx, cy + radius)
        quadTo(cx, cy, cx - radius, cy)
        quadTo(cx, cy, cx, cy - radius)
        close()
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
