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
import android.widget.RemoteViews
import io.openharness.mobile.R

/**
 * The single OpenHarness widget provider. Android requires providers to be
 * declared in the manifest, so the app cannot add a new entry to the widget
 * picker at runtime: the "OpenHarness" entry opens HarnessWidgetConfigureActivity,
 * where the user picks which generated design to show.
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
        }
    }

    companion object {
        private const val ACTION_REFRESH = "io.openharness.mobile.widget.REFRESH"
        private const val ACTION_TOGGLE_TODO = "io.openharness.mobile.widget.TOGGLE_TODO"
        private const val ALARM_REQUEST = 4812

        /** Redraws one widget from its bound design, or shows a placeholder. */
        fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val installed = WidgetStore.widgetFor(context, appWidgetId)
            val spec = installed?.let { WidgetSpec.parse(it.spec) } ?: placeholderSpec(context)
            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                .let { if (it <= 0) 250 else it.coerceIn(80, 640) }
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                .let { if (it <= 0) 110 else it.coerceIn(40, 640) }

            if (installed != null && spec.kind == "todo") {
                manager.updateAppWidget(appWidgetId, todoViews(context, spec, appWidgetId, widthDp, heightDp))
                manager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
                return
            }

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
        }

        private fun todoViews(
            context: Context,
            spec: WidgetSpec,
            appWidgetId: Int,
            widthDp: Int,
            heightDp: Int
        ): RemoteViews {
            // Make sure the initial tasks exist before the adapter reads them.
            WidgetStore.todos(context, appWidgetId, spec.todoItems)
            val views = RemoteViews(context.packageName, R.layout.harness_widget_todo)
            views.setImageViewBitmap(
                R.id.harness_widget_image,
                WidgetRenderer.render(context, spec.copy(lines = emptyList()), widthDp.toFloat(), heightDp.toFloat())
            )
            val titleWidth = (widthDp - 40).coerceAtLeast(40)
            views.setImageViewBitmap(
                R.id.harness_widget_title,
                WidgetRenderer.renderLabel(
                    context, spec.title.ifBlank { spec.name }, spec.titleColor, spec.font,
                    bold = true, sizeSp = spec.textSize + 2f,
                    widthDp = titleWidth.toFloat(), heightDp = 30f
                )
            )
            views.setImageViewBitmap(
                R.id.harness_widget_add,
                WidgetRenderer.renderButton(context, spec.accentColor, "+", 30f)
            )

            val adapter = Intent(context, HarnessWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            views.setRemoteAdapter(R.id.harness_widget_list, adapter)
            views.setEmptyView(R.id.harness_widget_list, R.id.harness_widget_empty)
            views.setTextColor(R.id.harness_widget_empty, spec.doneColor)
            views.setTextViewTextSize(R.id.harness_widget_empty, TypedValue.COMPLEX_UNIT_SP, spec.textSize)

            val toggle = Intent(context, HarnessWidgetProvider::class.java)
                .setAction(ACTION_TOGGLE_TODO)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            views.setPendingIntentTemplate(
                R.id.harness_widget_list,
                PendingIntent.getBroadcast(
                    context, appWidgetId * 10 + 1, toggle,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            val add = Intent(context, WidgetInputActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            views.setOnClickPendingIntent(
                R.id.harness_widget_add,
                PendingIntent.getActivity(
                    context, appWidgetId * 10 + 2, add,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            return views
        }

        private fun toggleTodo(context: Context, intent: Intent) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            )
            val position = intent.getIntExtra(EXTRA_TODO_POSITION, -1)
            if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || position < 0) return
            val spec = WidgetStore.widgetFor(context, appWidgetId)?.let { WidgetSpec.parse(it.spec) } ?: return
            if (spec.kind != "todo") return
            WidgetStore.toggleTodo(context, appWidgetId, position, spec.todoItems)
            AppWidgetManager.getInstance(context).notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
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
            val spec = WidgetStore.widgetFor(context, id)?.let { WidgetSpec.parse(it.spec) }
            spec != null && spec.kind == "display" &&
                spec.lines.any { it.type == "time" || it.type == "date" }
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
            lines = listOf(
                WidgetLine(type = "text", text = "OpenHarness", size = 15f, color = Color.WHITE, bold = true),
                WidgetLine(
                    type = "text",
                    text = context.getString(R.string.widget_placeholder),
                    size = 11f, color = Color.parseColor("#9AA0AA"), gap = 4f
                )
            )
        )
    }
}
