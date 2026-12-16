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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.R

/** Small input screen opened by the + button of a "todo" widget. */
class WidgetInputActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        setContent { TaskInput(::save) }
    }

    @Composable
    private fun TaskInput(onSave: (String) -> Unit) {
        val context = LocalContext.current
        var text by remember { mutableStateOf("") }
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0C0D11))
                .safeDrawingPadding()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                context.getString(R.string.widget_todo_title),
                color = Color(0xFFF2F3F5), fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(120) },
                placeholder = {
                    Text(
                        context.getString(R.string.widget_todo_hint),
                        color = Color(0xFF6E7683), fontSize = 14.sp
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { onSave(text) }),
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
                        .background(if (text.isBlank()) Color(0xFF1B1D26) else Color(0xFF4FD8BF))
                        .clickable(enabled = text.isNotBlank()) { onSave(text) }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        context.getString(R.string.widget_todo_save),
                        color = if (text.isBlank()) Color(0xFF6E7683) else Color(0xFF0D211D),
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
                        context.getString(R.string.widget_todo_cancel),
                        color = Color(0xFF9AA0AA), fontSize = 13.sp
                    )
                }
            }
        }
    }

    private fun save(value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) {
            finish()
            return
        }
        val seed = WidgetStore.widgetFor(this, appWidgetId)
            ?.let { WidgetSpec.parse(it.spec) }?.todoItems.orEmpty()
        WidgetStore.addTodo(this, appWidgetId, clean, seed)
        AppWidgetManager.getInstance(this).notifyAppWidgetViewDataChanged(appWidgetId, R.id.harness_widget_list)
        finish()
    }
}
