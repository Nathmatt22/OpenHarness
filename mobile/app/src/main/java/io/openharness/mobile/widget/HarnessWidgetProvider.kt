package io.openharness.mobile.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import io.openharness.mobile.R
import kotlin.math.max

/**
 * The single OpenHarness widget provider. Android requires providers to be
 * declared in the manifest, so the app cannot add a new entry to the widget
 * picker at runtime: the "OpenHarness" entry opens HarnessWidgetConfigureActivity,
 * where the user picks which generated design to show.
 */
class HarnessWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
        if (appWidgetIds.isNotEmpty()) schedule(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateWidget(context, appWidgetManager, appWidgetId)
        schedule(context)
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
            ACTION_REFRESH, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> refreshAll(context)
        }
    }

    companion object {
        private const val ACTION_REFRESH = "io.openharness.mobile.widget.REFRESH"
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

        /** Draws every placed widget now and plans the next minute refresh. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, HarnessWidgetProvider::class.java))
            if (ids.isEmpty()) {
                cancel(context)
                return
            }
            ids.forEach { updateWidget(context, manager, it) }
            schedule(context)
        }

        /**
         * Clocks are redrawn on the next minute boundary. Exact alarms are used
         * when Android allows them; otherwise the update may be a little late
         * while the phone sleeps (the launcher refreshes on wake).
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
