package io.openharness.mobile.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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
 * Draws a [WidgetSpec] into a bitmap. The same drawing serves the preview in
 * the conversation, the picker and the real home-screen widget (RemoteViews
 * cannot host a custom layout, so the bitmap is shown in an ImageView).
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
        draw(Canvas(bitmap), spec, width.toFloat(), height.toFloat(), density, now)
        return bitmap
    }

    private fun draw(
        canvas: Canvas,
        spec: WidgetSpec,
        width: Float,
        height: Float,
        density: Float,
        now: Long
    ) {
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

        val rows = mutableListOf<Row>()
        val date = Date(now)
        val locale = Locale.getDefault()
        for (line in spec.lines) {
            val text = when (line.type) {
                "time" -> formatPattern(line.format.ifBlank { "HH:mm" }, "HH:mm", date, locale)
                "date" -> formatPattern(line.format.ifBlank { "EEE d MMM" }, "EEE d MMM", date, locale)
                else -> line.text.replace("\\n", "\n")
            }
            if (line.type == "text") {
                for (chunk in text.split('\n')) {
                    if (chunk.isNotBlank()) rows.add(Row(chunk, line))
                }
            } else if (text.isNotBlank()) {
                rows.add(Row(text, line))
            }
        }
        if (rows.isEmpty()) return

        val pad = spec.padding * density
        val left = pad
        val right = width - pad
        val top = pad
        val bottom = height - pad
        val availableWidth = max(1f, right - left)
        val availableHeight = max(1f, bottom - top)

        fun paintFor(line: WidgetLine, scale: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = max(1f, line.size * density * scale)
            color = line.color
            typeface = Typeface.create(
                family(line.font),
                (if (line.bold) Typeface.BOLD else 0) or (if (line.italic) Typeface.ITALIC else 0)
            )
            letterSpacing = line.letterSpacing
            textAlign = when (spec.align) {
                "start" -> Paint.Align.LEFT
                "end" -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            line.glow?.let {
                setShadowLayer(max(2f * density, textSize * 0.12f), 0f, 0f, it)
            }
        }

        // First pass at nominal size: shrink all lines together when the
        // design is too large for the widget (resize, long text).
        var baseTotal = 0f
        var baseWidth = 0f
        rows.forEachIndexed { index, row ->
            val paint = paintFor(row.line, 1f)
            val fm = paint.fontMetrics
            if (index > 0) baseTotal += row.line.gap * density
            baseTotal += fm.descent - fm.ascent
            baseWidth = max(baseWidth, paint.measureText(row.text))
        }
        val fitHeight = if (baseTotal > availableHeight) availableHeight / baseTotal else 1f
        val fitWidth = if (baseWidth > availableWidth) availableWidth / baseWidth else 1f
        val scale = min(fitHeight, fitWidth).coerceIn(0.35f, 1f)

        val paints = rows.map { paintFor(it.line, scale) }
        val heights = paints.map { it.fontMetrics.let { fm -> fm.descent - fm.ascent } }
        var total = 0f
        rows.forEachIndexed { index, row ->
            if (index > 0) total += row.line.gap * density * scale
            total += heights[index]
        }

        var y = when (spec.valign) {
            "top" -> top
            "bottom" -> bottom - total
            else -> top + (availableHeight - total) / 2f
        }
        val x = when (spec.align) {
            "start" -> left
            "end" -> right
            else -> left + availableWidth / 2f
        }

        canvas.save()
        canvas.clipPath(shape)
        rows.forEachIndexed { index, row ->
            if (index > 0) y += row.line.gap * density * scale
            val paint = paints[index]
            canvas.drawText(row.text, x, y - paint.fontMetrics.ascent, paint)
            y += heights[index]
        }
        canvas.restore()
    }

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
