package io.openharness.mobile.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Quiz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Single mapping table, mirroring src/ui/icons.tsx on the desktop build. */
object HarnessIcons {
    fun of(name: String): ImageVector = when (name) {
        "code" -> Icons.Filled.Code
        "search" -> Icons.Filled.Search
        "check" -> Icons.Filled.CheckCircle
        "globe" -> Icons.Filled.Public
        "edit" -> Icons.Filled.Edit
        "shield" -> Icons.Filled.Security
        "layers" -> Icons.Filled.Layers
        "menu" -> Icons.Filled.Menu
        "chart" -> Icons.Filled.BarChart
        "workflow" -> Icons.Filled.AccountTree
        "settings" -> Icons.Filled.Settings
        "plus" -> Icons.Filled.Add
        "send" -> Icons.Filled.ArrowUpward
        "users" -> Icons.Filled.Person
        "chat" -> Icons.Outlined.ChatBubbleOutline
        "stop" -> Icons.Filled.Stop
        "chevron" -> Icons.Filled.KeyboardArrowDown
        "attach" -> Icons.Filled.AttachFile
        "image" -> Icons.Filled.Image
        "close" -> Icons.Filled.Close
        "study" -> Icons.Filled.School
        "quiz" -> Icons.Filled.Quiz
        "cards" -> Icons.Filled.Style
        "plan" -> Icons.Filled.CalendarMonth
        "copy" -> Icons.Filled.ContentCopy
        "share" -> Icons.Filled.Share
        "delete" -> Icons.Filled.Delete
        "refresh" -> Icons.Filled.Refresh
        else -> Icons.Filled.AutoAwesome
    }

    /** Le Pont mark: two white stems joined by an arch (same as the app icon). */
    val logo: ImageVector by lazy {
        ImageVector.Builder(
            name = "OpenHarnessLogo",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 4.5f); verticalLineTo(19.5f)
                moveTo(16f, 4.5f); verticalLineTo(19.5f)
            }
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 13.5f); curveTo(10.67f, 10.5f, 13.33f, 10.5f, 16f, 13.5f)
            }
        }.build()
    }
}
