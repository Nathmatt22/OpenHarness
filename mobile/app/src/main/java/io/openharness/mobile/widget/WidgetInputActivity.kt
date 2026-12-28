package io.openharness.mobile.widget

import android.appwidget.AppWidgetManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.R

/**
 * Small input screen opened by the + button of a Todo block, or by tapping a
 * Field block. Android widgets cannot host an EditText, so the app provides
 * this window and stores the text on the widget.
 */
class WidgetInputActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var kind = "todo"
    private var key = ""
    private var initial = ""
    private var titleText = ""
    private var placeholderText = ""
    private var saveLabel = ""
    private var isField = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        kind = intent?.getStringExtra(EXTRA_INPUT_KIND) ?: "todo"
        key = intent?.getStringExtra(EXTRA_INPUT_KEY).orEmpty()
        val spec = WidgetStore.widgetFor(this, appWidgetId)?.let { WidgetSpec.parse(it.spec) }
        if (kind == "field") {
            val field = spec?.blocks?.filterIsInstance<WidgetBlock.Field>()
                ?.firstOrNull { it.key == key }
            if (field == null) {
                finish()
                return
            }
            isField = true
            initial = WidgetStore.fieldValue(this, appWidgetId, field.key, field.value)
            titleText = field.label.ifBlank { getString(R.string.widget_field_title) }
            placeholderText = field.placeholder.ifBlank { getString(R.string.widget_todo_hint) }
            saveLabel = getString(R.string.widget_field_save)
        } else {
            val todo = spec?.blocks?.filterIsInstance<WidgetBlock.Todo>()?.firstOrNull()
            if (todo == null) {
                finish()
                return
            }
            titleText = getString(R.string.widget_todo_title)
            placeholderText = getString(R.string.widget_todo_hint)
            saveLabel = getString(R.string.widget_todo_save)
        }
        setContent {
            TaskInput(titleText, placeholderText, initial, saveLabel, isField, ::save)
        }
    }

    @Composable
    private fun TaskInput(
        title: String,
        placeholder: String,
        start: String,
        saveText: String,
        fieldMode: Boolean,
        onSave: (String) -> Unit
    ) {
        var text by remember { mutableStateOf(start) }
        val canSave = text.isNotBlank() || fieldMode
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0C0D11))
                .safeDrawingPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                title,
                color = Color(0xFFF2F3F5), fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(if (fieldMode) 240 else 120) },
                placeholder = {
                    Text(
                        placeholder,
                        color = Color(0xFF6E7683), fontSize = 14.sp
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { if (canSave) onSave(text) }),
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedBorderColor = Color(0xFF4FD8BF),
                    unfocusedBorderColor = Color(0xFF2A2E37),
                    focusedTextColor = Color(0xFFF2F3F5),
                    unfocusedTextColor = Color(0xFFF2F3F5),
                    cursorColor = Color(0xFF4FD8BF)
                )
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (canSave) Color(0xFF4FD8BF) else Color(0xFF1B1D26))
                        .clickable(enabled = canSave) { onSave(text) }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        saveText,
                        color = if (canSave) Color(0xFF0D211D) else Color(0xFF6E7683),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { finish() }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        getString(R.string.widget_todo_cancel),
                        color = Color(0xFF9AA0AA), fontSize = 13.sp
                    )
                }
            }
        }
    }

    private fun save(value: String) {
        if (isField) {
            // An empty text clears the field and shows its placeholder again.
            WidgetStore.setFieldValue(this, appWidgetId, key, value)
            HarnessWidgetProvider.refreshAll(this)
            finish()
            return
        }
        val clean = value.trim()
        if (clean.isEmpty()) {
            finish()
            return
        }
        val seed = WidgetStore.widgetFor(this, appWidgetId)
            ?.let { WidgetSpec.parse(it.spec) }
            ?.blocks?.filterIsInstance<WidgetBlock.Todo>()?.firstOrNull()?.items.orEmpty()
        WidgetStore.addTodo(this, appWidgetId, clean, seed)
        AppWidgetManager.getInstance(this).notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
        finish()
    }
}
