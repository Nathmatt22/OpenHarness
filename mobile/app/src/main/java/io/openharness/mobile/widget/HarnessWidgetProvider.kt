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
        }
    }

    companion object {
        private const val ACTION_REFRESH = "io.openharness.mobile.widget.REFRESH"
        private const val ACTION_TOGGLE_TODO = "io.openharness.mobile.widget.TOGGLE_TODO"
        private const val ACTION_COUNTER = "io.openharness.mobile.widget.COUNTER"
        private const val ALARM_REQUEST = 4812
        private const val MAX_FIELDS = 2
        private const val MAX_COUNTERS = 2

        private data class CounterSlots(
            val container: Int,
            val minus: Int,
            val value: Int,
            val plus: Int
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

        /** Redraws one widget from its bound design, or shows a placeholder. */
        fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val installed = WidgetStore.widgetFor(context, appWidgetId)
            val spec = installed?.let { WidgetSpec.parse(it.spec) } ?: placeholderSpec(context)
            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                .let { if (it <= 0) 250 else it.coerceIn(80, 640) }
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                .let { if (it <= 0) 110 else it.coerceIn(40, 640) }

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

            manager.updateAppWidget(appWidgetId, blocksViews(context, spec, appWidgetId, widthDp, heightDp))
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
            heightDp: Int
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
                val height = WidgetRenderer.linesHeightDp(lines.lines)
                views.setImageViewBitmap(
                    R.id.harness_widget_lines,
                    WidgetRenderer.renderLines(context, lines.lines, lines.align, innerWidth, height)
                )
            } else {
                views.setViewVisibility(R.id.harness_widget_lines, View.GONE)
            }

            bindFields(context, views, spec, appWidgetId, innerWidth)
            bindCounters(context, views, spec, appWidgetId, innerWidth)
            bindTodo(context, views, spec, appWidgetId, innerWidth)
            return views
        }

        private fun bindFields(
            context: Context,
            views: RemoteViews,
            spec: WidgetSpec,
            appWidgetId: Int,
            innerWidth: Float
        ) {
            val fields = spec.blocks.filterIsInstance<WidgetBlock.Field>().take(MAX_FIELDS)
            fieldSlots.forEachIndexed { index, slotId ->
                val block = fields.getOrNull(index)
                if (block == null) {
                    views.setViewVisibility(slotId, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(slotId, View.VISIBLE)
                val value = WidgetStore.fieldValue(context, appWidgetId, block.key, block.value)
                views.setImageViewBitmap(
                    slotId,
                    WidgetRenderer.renderField(context, innerWidth, 40f, block, value)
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
            innerWidth: Float
        ) {
            val counters = spec.blocks.filterIsInstance<WidgetBlock.Counter>().take(MAX_COUNTERS)
            counterSlots.forEachIndexed { index, slots ->
                val block = counters.getOrNull(index)
                if (block == null) {
                    views.setViewVisibility(slots.container, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(slots.container, View.VISIBLE)
                val value = WidgetStore.counterValue(
                    context, appWidgetId, block.key, block.number, block.min, block.max
                )
                views.setImageViewBitmap(slots.minus, WidgetRenderer.renderButton(context, block.accentColor, "−", 30f))
                views.setImageViewBitmap(slots.plus, WidgetRenderer.renderButton(context, block.accentColor, "+", 30f))
                views.setImageViewBitmap(
                    slots.value,
                    WidgetRenderer.renderCounter(context, (innerWidth - 64f).coerceAtLeast(36f), 30f, block, value)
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
            innerWidth: Float
        ) {
            val todo = spec.blocks.filterIsInstance<WidgetBlock.Todo>().firstOrNull()
            if (todo == null) {
                views.setViewVisibility(R.id.harness_widget_todo, View.GONE)
                return
            }
            views.setViewVisibility(R.id.harness_widget_todo, View.VISIBLE)
            // Make sure the initial tasks exist before the adapter reads them.
            WidgetStore.todos(context, appWidgetId, todo.items)

            val titleWidth = (innerWidth - 34f).coerceAtLeast(30f)
            views.setImageViewBitmap(
                R.id.harness_widget_title,
                WidgetRenderer.renderLabel(
                    context, todo.title.ifBlank { spec.name }, todo.titleColor, todo.font,
                    bold = true, sizeSp = todo.textSize + 2f,
                    widthDp = titleWidth, heightDp = 28f
                )
            )
            views.setImageViewBitmap(
                R.id.harness_widget_add,
                WidgetRenderer.renderButton(context, todo.accentColor, "+", 28f)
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
