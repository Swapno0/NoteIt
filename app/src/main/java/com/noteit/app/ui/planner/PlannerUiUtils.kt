package com.noteit.app.ui.planner

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noteit.app.model.DueCountdownResult
import com.noteit.app.model.DueUrgency
import com.noteit.app.model.NotionColor
import java.time.LocalDate

@Composable
fun notionPillColors(notionColor: NotionColor): Pair<Color, Color> {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.45f
    val bg = if (isDark) Color(notionColor.darkBgArgb) else Color(notionColor.lightBgArgb)
    val fg = if (isDark) {
        androidx.compose.ui.graphics.lerp(Color(notionColor.accentArgb), Color.White, 0.45f)
    } else {
        Color(notionColor.accentArgb)
    }
    return bg to fg
}

@Composable
fun NotionPill(
    text: String,
    notionColor: NotionColor,
    modifier: Modifier = Modifier,
    maxLines: Int = 1
) {
    val (bg, fg) = notionPillColors(notionColor)
    Surface(
        color = bg,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun DueCountdownPill(
    due: DueCountdownResult,
    modifier: Modifier = Modifier
) {
    val color = when (due.urgency) {
        DueUrgency.NONE -> NotionColor.GRAY
        DueUrgency.OVERDUE -> NotionColor.RED
        DueUrgency.TODAY -> NotionColor.ORANGE
        DueUrgency.SOON -> NotionColor.YELLOW
        DueUrgency.UPCOMING -> NotionColor.GREEN
    }
    NotionPill(text = due.label, notionColor = color, modifier = modifier)
}

fun showAndroidDatePicker(
    context: Context,
    initialEpochDay: Long?,
    onSelected: (Long) -> Unit
) {
    val initial = initialEpochDay?.let { LocalDate.ofEpochDay(it) } ?: LocalDate.now()
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            onSelected(LocalDate.of(year, month + 1, dayOfMonth).toEpochDay())
        },
        initial.year,
        initial.monthValue - 1,
        initial.dayOfMonth
    ).show()
}

fun showAndroidTimePicker(
    context: Context,
    initialMinutes: Int?,
    onSelected: (Int) -> Unit
) {
    val safe = (initialMinutes ?: (9 * 60)).coerceIn(0, 1439)
    TimePickerDialog(
        context,
        { _, hourOfDay, minute ->
            onSelected(hourOfDay * 60 + minute)
        },
        safe / 60,
        safe % 60,
        false
    ).show()
}
