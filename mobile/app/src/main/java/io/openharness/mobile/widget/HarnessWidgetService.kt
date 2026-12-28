package io.openharness.mobile.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.util.TypedValue
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import io.openharness.mobile.R

/** Extra set by a list item click; read by HarnessWidgetProvider. */
const val EXTRA_TODO_POSITION = "io.openharness.mobile.widget.POSITION"

/** Feeds the scrollable task list of a widget's Todo block. */
class HarnessWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        TodoViewsFactory(applicationContext, intent)
}

class TodoViewsFactory(private val context: Context, intent: Intent) :
    RemoteViewsService.RemoteViewsFactory {

    private val appWidgetId = intent.getIntExtra(
        AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
    )
    private var items: List<TodoItem> = emptyList()
    private var style: WidgetBlock.Todo? = null

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val installed = WidgetStore.widgetFor(context, appWidgetId)
        val spec = installed?.let { WidgetSpec.parse(it.spec) }
        style = spec?.blocks?.filterIsInstance<WidgetBlock.Todo>()?.firstOrNull()
        items = WidgetStore.todos(context, appWidgetId, style?.items.orEmpty())
    }

    override fun onDestroy() {}

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews? {
        val item = items.getOrNull(position) ?: return null
        val todo = style ?: return null
        val views = RemoteViews(context.packageName, R.layout.harness_widget_item)
        views.setTextViewText(
            R.id.harness_widget_item_text,
            (if (item.done) "✓  " else "○  ") + item.text
        )
        views.setTextColor(
            R.id.harness_widget_item_text,
            if (item.done) todo.doneColor else todo.itemColor
        )
        val scale = HarnessWidgetProvider.layoutScale(context, appWidgetId)
        views.setTextViewTextSize(
            R.id.harness_widget_item_text, TypedValue.COMPLEX_UNIT_SP,
            (todo.textSize * scale).coerceIn(10f, 32f)
        )
        views.setInt(
            R.id.harness_widget_item_text, "setPaintFlags",
            if (item.done) Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG else Paint.ANTI_ALIAS_FLAG
        )
        views.setOnClickFillInIntent(
            R.id.harness_widget_item_text,
            Intent().putExtra(EXTRA_TODO_POSITION, position)
        )
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
