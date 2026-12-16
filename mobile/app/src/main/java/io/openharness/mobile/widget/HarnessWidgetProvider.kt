package io.openharness.mobile.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.openharness.mobile.R

/** Extras sent to WidgetInputActivity (todo add or field edit) and counter taps. */
const val EXTRA_INPUT_KIND = "io.openharness.mobile.widget.INPUT_KIND"
const val EXTRA_INPUT_KEY = "io.openharness.mobile.widget.INPUT_KEY"
const val EXTRA_COUNTER_KEY = "io.openharness.mobile.widget.COUNTER_KEY"
const val EXTRA_COUNTER_DELTA = "io.openharness.mobile.widget.COUNTER_DELTA"
const val EXTRA_STOPWATCH_KEY = "io.openharness.mobile.widget.STOPWATCH_KEY"
const val EXTRA_STOPWATCH_ACTION = "io.openharness.mobile.widget.STOPWATCH_ACTION"

/**
 * The single OpenHarness widget provider. Android requires providers to be
 * declared in the manifest, so the app cannot add a new entry to the widget
 * picker at runtime: the "OpenHarness" entry opens HarnessWidgetConfigureActivity,
 * where the user picks which generated design to show.
 *
 * A widget is made of blocks stacked vertically: Lines (drawn in one bitmap),
 * Field (tap to type in a small app window), Counter (- / + buttons) and Todo
 * (scrollable list). All are RemoteViews so Android can host them.
 */
class HarnessWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
        if (appWidgetIds.isEmpty()) cancel(context)
        else if (needsTick(context, appWidgetIds)) schedule(context) else cancel(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateWidget(context, appWidgetManager, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetStore.unbind(context, appWidgetIds)
        if (!hasWidgets(context)) cancel(context)
    }

    override fun onDisabled(context: Context) {
        cancel(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> refreshAll(context)
            ACTION_TOGGLE_TODO -> toggleTodo(context, intent)
            ACTION_COUNTER -> bumpCounter(context, intent)
            ACTION_STOPWATCH -> stopwatchAction(context, intent)
        }
    }

    companion object {
        private const val ACTION_REFRESH = "io.openharness.mobile.widget.REFRESH"
        private const val ACTION_TOGGLE_TODO = "io.openharness.mobile.widget.TOGGLE_TODO"
        private const val ACTION_COUNTER = "io.openharness.mobile.widget.COUNTER"
        private const val ACTION_STOPWATCH = "io.openharness.mobile.widget.STOPWATCH"
        private const val STOPWATCH_TOGGLE = "toggle"
        private const val STOPWATCH_RESET = "reset"
        private const val ALARM_REQUEST = 4812
        private const val MAX_FIELDS = 2
        private const val MAX_COUNTERS = 2

        private data class CounterSlots(
            val container: Int,
            val minus: Int,
            val value: Int,
            val plus: Int
        )

        private data class MediaSlots(
            val container: Int,
            val still: Int,
            val flipper: Int
        )

        private val mediaSlots = listOf(
            MediaSlots(
                R.id.harness_widget_anim,
                R.id.harness_widget_anim_still,
                R.id.harness_widget_anim_flip
            ),
            MediaSlots(
                R.id.harness_widget_anim_2,
                R.id.harness_widget_anim_2_still,
                R.id.harness_widget_anim_2_flip
            )
        )

        private val fieldSlots = intArrayOf(
            R.id.harness_widget_field_1,
            R.id.harness_widget_field_2
        )

        private val counterSlots = listOf(
            CounterSlots(
                R.id.harness_widget_counter_1,
                R.id.harness_widget_counter_1_minus,
                R.id.harness_widget_counter_1_value,
                R.id.harness_widget_counter_1_plus
            ),
            CounterSlots(
                R.id.harness_widget_counter_2,
                R.id.harness_widget_counter_2_minus,
                R.id.harness_widget_counter_2_value,
                R.id.harness_widget_counter_2_plus
            )
        )

        /**
         * Current widget size in dp. In portrait the width is the minimum
         * width and the height is the maximum height Android reports, so the
         * design fills the widget after any resize on the home screen.
         */
        fun widgetSizeDp(context: Context, appWidgetId: Int): Pair<Int, Int> {
            val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                .let { if (it <= 0) 250 else it.coerceIn(80, 640) }
            val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val height = (if (maxHeight > 0) maxHeight else minHeight)
                .let { if (it <= 0) 110 else it.coerceIn(40, 640) }
            return width to height
        }

        /**
         * Text and row scale for a resized widget (Android 12+ can change row
         * heights; older versions keep fixed rows and only grow the lines).
         */
        fun layoutScale(context: Context, appWidgetId: Int): Float {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1f
            val spec = WidgetStore.widgetFor(context, appWidgetId)
                ?.let { WidgetSpec.parse(it.spec) } ?: return 1f
            val (_, height) = widgetSizeDp(context, appWidgetId)
            return fitScale(spec, height)
        }

        /**
         * Scale that makes every block fit the height available inside the
         * widget. Below 1 everything shrinks (small widget, many blocks) so
         * nothing is cut at the bottom; above 1 it grows on larger widgets,
         * leaving the extra room to the todo list when there is one.
         */
        private fun fitScale(spec: WidgetSpec, heightDp: Int): Float {
            val lines = spec.blocks.filterIsInstance<WidgetBlock.Lines>().firstOrNull()
            val linesBase = if (lines != null && lines.lines.isNotEmpty()) {
                WidgetRenderer.linesHeightDp(lines.lines) + 4f
            } else 0f
            val fields = spec.blocks.count { it is WidgetBlock.Field }
            val counters = spec.blocks.count { it is WidgetBlock.Counter }
            val stopwatch = spec.blocks.count { it is WidgetBlock.Stopwatch }
            val media = spec.blocks.sumOf { block ->
                when (block) {
                    is WidgetBlock.Animation -> (block.height + 4f).toDouble()
                    is WidgetBlock.Canvas -> (block.height + 4f).toDouble()
                    else -> 0.0
                }
            }.toFloat()
            val hasTodo = spec.blocks.any { it is WidgetBlock.Todo }
            val above = linesBase + fields * 44f + counters * 34f + stopwatch * 38f + media
            // A small slack absorbs the bottom margin and launcher rounding.
            val need = above + (if (hasTodo) 56f else 4f) + 4f
            if (need <= 0f) return 1f
            val available = (heightDp - 2f * spec.padding).coerceAtLeast(16f)
            val ratio = available / need
            return if (hasTodo) ratio.coerceIn(0.45f, 1.25f) else ratio.coerceIn(0.45f, 1.9f)
        }

        /** Redraws one widget from its bound design, or shows a placeholder. */
        fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val installed = WidgetStore.widgetFor(context, appWidgetId)
            val spec = installed?.let { WidgetSpec.parse(it.spec) } ?: placeholderSpec(context)
            val (widthDp, heightDp) = widgetSizeDp(context, appWidgetId)

            val interactive = spec.blocks.any { it !is WidgetBlock.Lines }
            if (!interactive) {
                val bitmap = WidgetRenderer.render(context, spec, widthDp.toFloat(), heightDp.toFloat())
                val views = RemoteViews(context.packageName, R.layout.harness_widget)
                views.setImageViewBitmap(R.id.harness_widget_image, bitmap)
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    val pending = PendingIntent.getActivity(
                        context, 0, launch,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(R.id.harness_widget_image, pending)
                }
                manager.updateAppWidget(appWidgetId, views)
                return
            }

            manager.updateAppWidget(
                appWidgetId,
                blocksViews(context, spec, appWidgetId, widthDp, heightDp, fitScale(spec, heightDp))
            )
            if (spec.blocks.any { it is WidgetBlock.Todo }) {
                manager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
            }
        }

        /** Builds the interactive layout: bitmap background + RemoteViews blocks. */
        private fun blocksViews(
            context: Context,
            spec: WidgetSpec,
            appWidgetId: Int,
            widthDp: Int,
            heightDp: Int,
            scale: Float
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.harness_widget_blocks)
            views.setImageViewBitmap(
                R.id.harness_widget_image,
                WidgetRenderer.renderBackground(context, spec, widthDp.toFloat(), heightDp.toFloat())
            )
            val density = context.resources.displayMetrics.density
            val padPx = (spec.padding * density).toInt().coerceIn(0, (80f * density).toInt())
            views.setViewPadding(R.id.harness_widget_content, padPx, padPx, padPx, padPx)
            val innerWidth = (widthDp - 2f * spec.padding).coerceAtLeast(60f)

            val lines = spec.blocks.filterIsInstance<WidgetBlock.Lines>().firstOrNull()
            if (lines != null && lines.lines.isNotEmpty()) {
                views.setViewVisibility(R.id.harness_widget_lines, View.VISIBLE)
                val scaled = lines.lines.map {
                    it.copy(size = it.size * scale, gap = it.gap * scale)
                }
                val height = WidgetRenderer.linesHeightDp(scaled)
                resizeHeight(views, R.id.harness_widget_lines, height)
                views.setImageViewBitmap(
                    R.id.harness_widget_lines,
                    WidgetRenderer.renderLines(context, scaled, lines.align, innerWidth, height)
                )
            } else {
                views.setViewVisibility(R.id.harness_widget_lines, View.GONE)
            }

            bindFields(context, views, spec, appWidgetId, innerWidth, scale)
            bindCounters(context, views, spec, appWidgetId, innerWidth, scale)
            bindStopwatch(context, views, spec, appWidgetId, scale)
            bindMedia(context, views, spec, innerWidth, scale)
            bindTodo(context, views, spec, appWidgetId, innerWidth, scale)
            return views
        }

        private fun resizeHeight(views: RemoteViews, viewId: Int, heightDp: Float) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setViewLayoutHeight(viewId, heightDp, TypedValue.COMPLEX_UNIT_DIP)
            }
        }

        private fun resizeWidth(views: RemoteViews, viewId: Int, widthDp: Float) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setViewLayoutWidth(viewId, widthDp, TypedValue.COMPLEX_UNIT_DIP)
            }
        }

        private fun bindFields(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            appWidgetId: Int,
            innerWidth: Float,
            scale: Float
        ) {
            val fields = spec.blocks.filterIsInstance<WidgetBlock.Field>().take(MAX_FIELDS)
            val height = 40f * scale
            fieldSlots.forEachIndexed { index, slotId ->
                val block = fields.getOrNull(index)
                if (block == null) {
                    views.setViewVisibility(slotId, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(slotId, View.VISIBLE)
                resizeHeight(views, slotId, height)
                val value = WidgetStore.fieldValue(context, appWidgetId, block.key, block.value)
                views.setImageViewBitmap(
                    slotId,
                    WidgetRenderer.renderField(
                        context, innerWidth, height,
                        block.copy(textSize = block.textSize * scale), value
                    )
                )
                val edit = Intent(context, WidgetInputActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    .putExtra(EXTRA_INPUT_KIND, "field")
                    .putExtra(EXTRA_INPUT_KEY, block.key)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                views.setOnClickPendingIntent(
                    slotId,
                    PendingIntent.getActivity(
                        context, appWidgetId * 100 + 10 + index, edit,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
        }

        private fun bindCounters(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            appWidgetId: Int,
            innerWidth: Float,
            scale: Float
        ) {
            val counters = spec.blocks.filterIsInstance<WidgetBlock.Counter>().take(MAX_COUNTERS)
            val rowSize = 30f * scale
            counterSlots.forEachIndexed { index, slots ->
                val block = counters.getOrNull(index)
                if (block == null) {
                    views.setViewVisibility(slots.container, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(slots.container, View.VISIBLE)
                resizeHeight(views, slots.container, rowSize)
                resizeWidth(views, slots.minus, rowSize)
                resizeHeight(views, slots.minus, rowSize)
                resizeWidth(views, slots.plus, rowSize)
                resizeHeight(views, slots.plus, rowSize)
                resizeHeight(views, slots.value, rowSize)
                val value = WidgetStore.counterValue(
                    context, appWidgetId, block.key, block.number, block.min, block.max
                )
                views.setImageViewBitmap(slots.minus, WidgetRenderer.renderButton(context, block.accentColor, "−", rowSize))
                views.setImageViewBitmap(slots.plus, WidgetRenderer.renderButton(context, block.accentColor, "+", rowSize))
                views.setImageViewBitmap(
                    slots.value,
                    WidgetRenderer.renderCounter(
                        context, (innerWidth - 2f * rowSize - 4f).coerceAtLeast(36f), rowSize,
                        block.copy(textSize = block.textSize * scale), value
                    )
                )
                views.setOnClickPendingIntent(
                    slots.minus,
                    counterPending(context, appWidgetId, block.key, -block.step, index * 2)
                )
                views.setOnClickPendingIntent(
                    slots.plus,
                    counterPending(context, appWidgetId, block.key, block.step, index * 2 + 1)
                )
            }
        }

        private fun counterPending(
            context: Context,
            appWidgetId: Int,
            key: String,
            delta: Int,
            offset: Int
        ): PendingIntent {
            val intent = Intent(context, HarnessWidgetProvider::class.java)
                .setAction(ACTION_COUNTER)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_COUNTER_KEY, key)
                .putExtra(EXTRA_COUNTER_DELTA, delta)
            return PendingIntent.getBroadcast(
                context, appWidgetId * 100 + 20 + offset, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun bindTodo(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            appWidgetId: Int,
            innerWidth: Float,
            scale: Float
        ) {
            val todo = spec.blocks.filterIsInstance<WidgetBlock.Todo>().firstOrNull()
            if (todo == null) {
                views.setViewVisibility(R.id.harness_widget_todo, View.GONE)
                return
            }
            views.setViewVisibility(R.id.harness_widget_todo, View.VISIBLE)
            // Make sure the initial tasks exist before the adapter reads them.
            WidgetStore.todos(context, appWidgetId, todo.items)

            val titleHeight = 28f * scale
            val buttonSize = 28f * scale
            val titleWidth = (innerWidth - buttonSize - 6f).coerceAtLeast(30f)
            resizeHeight(views, R.id.harness_widget_title, titleHeight)
            resizeWidth(views, R.id.harness_widget_add, buttonSize)
            resizeHeight(views, R.id.harness_widget_add, buttonSize)
            views.setImageViewBitmap(
                R.id.harness_widget_title,
                WidgetRenderer.renderLabel(
                    context, todo.title.ifBlank { spec.name }, todo.titleColor, todo.font,
                    bold = true, sizeSp = (todo.textSize + 2f) * scale,
                    widthDp = titleWidth, heightDp = titleHeight
                )
            )
            views.setImageViewBitmap(
                R.id.harness_widget_add,
                WidgetRenderer.renderButton(context, todo.accentColor, "+", buttonSize)
            )

            val adapter = Intent(context, HarnessWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            views.setRemoteAdapter(R.id.harness_widget_list, adapter)
            views.setEmptyView(R.id.harness_widget_list, R.id.harness_widget_empty)
            views.setTextColor(R.id.harness_widget_empty, todo.doneColor)
            views.setTextViewTextSize(R.id.harness_widget_empty, TypedValue.COMPLEX_UNIT_SP, todo.textSize)

            val toggle = Intent(context, HarnessWidgetProvider::class.java)
                .setAction(ACTION_TOGGLE_TODO)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            views.setPendingIntentTemplate(
                R.id.harness_widget_list,
                PendingIntent.getBroadcast(
                    context, appWidgetId * 100 + 1, toggle,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            val add = Intent(context, WidgetInputActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_INPUT_KIND, "todo")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            views.setOnClickPendingIntent(
                R.id.harness_widget_add,
                PendingIntent.getActivity(
                    context, appWidgetId * 100 + 2, add,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }

        /**
         * Stopwatch block: Android's Chronometer ticks in the launcher on its
         * own, so only start/pause/reset touch the app. The base is computed
         * from the stored wall-clock start so it stays right after a redraw.
         */
        private fun bindStopwatch(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            appWidgetId: Int,
            scale: Float
        ) {
            val watch = spec.blocks.filterIsInstance<WidgetBlock.Stopwatch>().firstOrNull()
            if (watch == null) {
                views.setViewVisibility(R.id.harness_widget_stopwatch, View.GONE)
                return
            }
            views.setViewVisibility(R.id.harness_widget_stopwatch, View.VISIBLE)
            val rowSize = 34f * scale
            val buttonSize = 32f * scale
            resizeHeight(views, R.id.harness_widget_stopwatch, rowSize)
            resizeWidth(views, R.id.harness_widget_stopwatch_toggle, buttonSize)
            resizeHeight(views, R.id.harness_widget_stopwatch_toggle, buttonSize)
            resizeWidth(views, R.id.harness_widget_stopwatch_reset, buttonSize)
            resizeHeight(views, R.id.harness_widget_stopwatch_reset, buttonSize)

            val state = WidgetStore.stopwatchState(context, appWidgetId, watch.key)
            val elapsed = state.currentElapsed()
            val base = android.os.SystemClock.elapsedRealtime() - elapsed
            val format = if (watch.label.isBlank()) null else watch.label.replace("%", "%%") + "  %s"
            views.setChronometer(R.id.harness_widget_stopwatch_time, base, format, state.running)
            views.setTextColor(R.id.harness_widget_stopwatch_time, watch.color)
            views.setTextViewTextSize(
                R.id.harness_widget_stopwatch_time, TypedValue.COMPLEX_UNIT_SP,
                (watch.textSize + 4f) * scale
            )
            views.setImageViewBitmap(
                R.id.harness_widget_stopwatch_toggle,
                WidgetRenderer.renderButton(context, watch.accentColor, if (state.running) "II" else "▶", buttonSize)
            )
            views.setImageViewBitmap(
                R.id.harness_widget_stopwatch_reset,
                WidgetRenderer.renderButton(context, watch.accentColor, "↺", buttonSize)
            )
            views.setOnClickPendingIntent(
                R.id.harness_widget_stopwatch_toggle,
                stopwatchPending(context, appWidgetId, watch.key, STOPWATCH_TOGGLE, 60)
            )
            views.setOnClickPendingIntent(
                R.id.harness_widget_stopwatch_reset,
                stopwatchPending(context, appWidgetId, watch.key, STOPWATCH_RESET, 61)
            )
        }

        /**
         * Animated blocks (presets and free-form canvas): pre-rendered frames
         * flipped by the native ViewFlipper inside the launcher. Only Android
         * 12+ lets RemoteViews add views to a flipper; older versions show one
         * still frame. A static canvas also uses the still image.
         */
        private fun bindMedia(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            innerWidth: Float,
            scale: Float
        ) {
            val media = spec.blocks.filter { it is WidgetBlock.Animation || it is WidgetBlock.Canvas }
                .take(mediaSlots.size)
            mediaSlots.forEachIndexed { index, slots ->
                val block = media.getOrNull(index)
                if (block == null) {
                    views.setViewVisibility(slots.container, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(slots.container, View.VISIBLE)
                val height = when (block) {
                    is WidgetBlock.Animation -> block.height
                    is WidgetBlock.Canvas -> block.height
                    else -> 52f
                }
                val interval = when (block) {
                    is WidgetBlock.Animation -> block.interval
                    is WidgetBlock.Canvas -> block.interval
                    else -> 110
                }
                val shownHeight = (height * scale).coerceAtLeast(24f)
                resizeHeight(views, slots.container, shownHeight)

                val frames: List<android.graphics.Bitmap> = when (block) {
                    is WidgetBlock.Animation ->
                        WidgetRenderer.renderAnimationFrames(context, block, innerWidth, shownHeight)
                    is WidgetBlock.Canvas ->
                        WidgetRenderer.renderCanvasFrames(context, block, innerWidth, shownHeight)
                    else -> emptyList()
                }
                if (frames.isEmpty()) {
                    views.setViewVisibility(slots.container, View.GONE)
                    return@forEachIndexed
                }
                if (frames.size > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    views.setViewVisibility(slots.still, View.GONE)
                    views.setViewVisibility(slots.flipper, View.VISIBLE)
                    views.removeAllViews(slots.flipper)
                    views.setInt(slots.flipper, "setFlipInterval", interval.coerceIn(60, 1000))
                    frames.forEach { frame ->
                        val child = RemoteViews(context.packageName, R.layout.harness_widget_anim_frame)
                        child.setImageViewBitmap(R.id.harness_widget_anim_bitmap, frame)
                        views.addView(slots.flipper, child)
                    }
                } else {
                    views.setViewVisibility(slots.flipper, View.GONE)
                    views.setViewVisibility(slots.still, View.VISIBLE)
                    views.setImageViewBitmap(slots.still, frames.first())
                }
            }
        }

        private fun stopwatchPending(
            context: Context,
            appWidgetId: Int,
            key: String,
            action: String,
            offset: Int
        ): PendingIntent {
            val intent = Intent(context, HarnessWidgetProvider::class.java)
                .setAction(ACTION_STOPWATCH)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_STOPWATCH_KEY, key)
                .putExtra(EXTRA_STOPWATCH_ACTION, action)
            return PendingIntent.getBroadcast(
                context, appWidgetId * 100 + offset, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun stopwatchAction(context: Context, intent: Intent) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            )
            val key = intent.getStringExtra(EXTRA_STOPWATCH_KEY) ?: return
            val action = intent.getStringExtra(EXTRA_STOPWATCH_ACTION) ?: return
            if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
            val spec = WidgetStore.widgetFor(context, appWidgetId)?.let { WidgetSpec.parse(it.spec) } ?: return
            val watch = spec.blocks.filterIsInstance<WidgetBlock.Stopwatch>().firstOrNull { it.key == key } ?: return
            if (action == STOPWATCH_RESET) WidgetStore.resetStopwatch(context, appWidgetId, watch.key)
            else WidgetStore.toggleStopwatch(context, appWidgetId, watch.key)
            updateWidget(context, AppWidgetManager.getInstance(context), appWidgetId)
        }

        private fun toggleTodo(context: Context, intent: Intent) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            )
            val position = intent.getIntExtra(EXTRA_TODO_POSITION, -1)
            if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || position < 0) return
            val spec = WidgetStore.widgetFor(context, appWidgetId)?.let { WidgetSpec.parse(it.spec) } ?: return
            val todo = spec.blocks.filterIsInstance<WidgetBlock.Todo>().firstOrNull() ?: return
            WidgetStore.toggleTodo(context, appWidgetId, position, todo.items)
            AppWidgetManager.getInstance(context).notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
        }

        private fun bumpCounter(context: Context, intent: Intent) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            )
            val key = intent.getStringExtra(EXTRA_COUNTER_KEY) ?: return
            val delta = intent.getIntExtra(EXTRA_COUNTER_DELTA, 0)
            if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || delta == 0) return
            val spec = WidgetStore.widgetFor(context, appWidgetId)?.let { WidgetSpec.parse(it.spec) } ?: return
            val block = spec.blocks.filterIsInstance<WidgetBlock.Counter>().firstOrNull { it.key == key } ?: return
            WidgetStore.bumpCounter(context, appWidgetId, key, delta, block.number, block.min, block.max)
            updateWidget(context, AppWidgetManager.getInstance(context), appWidgetId)
        }

        /** Draws every placed widget now and plans the next minute refresh. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, HarnessWidgetProvider::class.java))
            if (ids.isEmpty()) {
                cancel(context)
                return
            }
            ids.forEach { updateWidget(context, manager, it) }
            if (needsTick(context, ids)) schedule(context) else cancel(context)
        }

        /** A minute wake-up is only useful for widgets that show time or date. */
        private fun needsTick(context: Context, ids: IntArray): Boolean = ids.any { id ->
            val spec = WidgetStore.widgetFor(context, id)?.let { WidgetSpec.parse(it.spec) } ?: return@any false
            spec.blocks.filterIsInstance<WidgetBlock.Lines>().any { block ->
                block.lines.any { it.type == "time" || it.type == "date" }
            }
        }

        /**
         * Clocks are redrawn on the next minute boundary with an exact alarm
         * (the manifest declares SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM, so it
         * is allowed on every supported Android version). If the user revoked
         * the alarm permission, an inexact alarm plus the unlock refresh in
         * OpenHarnessApplication keep the clock current.
         */
        fun schedule(context: Context) {
            val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pending = refreshIntent(context)
            val next = System.currentTimeMillis() / 60_000L * 60_000L + 60_500L
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
            try {
                if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            } catch (_: SecurityException) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            }
        }

        fun cancel(context: Context) {
            val manager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            manager.cancel(refreshIntent(context))
        }

        private fun refreshIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                ALARM_REQUEST,
                Intent(context, HarnessWidgetProvider::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun hasWidgets(context: Context): Boolean = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, HarnessWidgetProvider::class.java)).isNotEmpty()

        private fun placeholderSpec(context: Context): WidgetSpec = WidgetSpec(
            name = "OpenHarness",
            background = WidgetBackground(listOf(Color.parseColor("#1B1D26"), Color.parseColor("#0C0D11")), "vertical"),
            radius = 20f,
            border = WidgetBorder(Color.parseColor("#2A2E37"), 1f),
            padding = 12f,
            align = "center",
            valign = "center",
            blocks = listOf(
                WidgetBlock.Lines(
                    lines = listOf(
                        WidgetLine(type = "text", text = "OpenHarness", size = 15f, color = Color.WHITE, bold = true),
                        WidgetLine(
                            type = "text",
                            text = context.getString(R.string.widget_placeholder),
                            size = 11f, color = Color.parseColor("#9AA0AA"), gap = 4f
                        )
                    ),
                    align = "center",
                    valign = "center"
                )
            )
        )
    }
}
