package com.noteit.app.documents

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import com.noteit.app.R
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DocumentThemeTokens
import com.noteit.app.ui.theme.LocalDocumentTheme
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
internal fun GraphScopePill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val bg = when {
        selected -> docTheme.activePillBackground
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> docTheme.mutedTextColor.copy(alpha = 0.35f)
        selected -> docTheme.activePillContent
        else -> docTheme.mutedTextColor
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = docTheme.chromeFontFamily,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg
        )
    }
}

@Composable
internal fun GraphControlsPanel(
    settings: GraphFilterSettings,
    onSettingsChange: (GraphFilterSettings) -> Unit,
    onResetForces: () -> Unit,
    onClose: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = docTheme.elevatedSurface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, docTheme.hairlineBorder),
        shadowElevation = 8.dp,
        modifier = Modifier
            .widthIn(min = 252.dp, max = 284.dp)
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Filters & Display",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.bodyTextColor,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, "Close panel", tint = docTheme.mutedTextColor, modifier = Modifier.size(16.dp))
                }
            }

            // Search input
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(docTheme.editorCanvas)
                    .border(1.dp, docTheme.hairlineBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                Icon(Icons.Default.Search, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = settings.query,
                    onValueChange = { onSettingsChange(settings.copy(query = it)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        color = docTheme.bodyTextColor,
                        fontFamily = docTheme.chromeFontFamily
                    ),
                    cursorBrush = SolidColor(docTheme.linkColor),
                    decorationBox = { inner ->
                        if (settings.query.isEmpty()) {
                            Text(
                                "Filter title, folder, or #tag",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.mutedTextColor.copy(alpha = 0.7f)
                            )
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f)
                )
                if (settings.query.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear filter",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier
                            .size(15.dp)
                            .clickable { onSettingsChange(settings.copy(query = "")) }
                    )
                }
            }

            if (settings.scope == GraphScopeMode.LOCAL) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Depth",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor,
                        modifier = Modifier.weight(1f)
                    )
                    listOf(1, 2, 3).forEach { hop ->
                        GraphScopePill(
                            label = "$hop",
                            selected = settings.localDepth == hop,
                            enabled = true,
                            onClick = { onSettingsChange(settings.copy(localDepth = hop)) }
                        )
                    }
                }
            }

            GraphToggleRow("Tags", settings.showTags) { onSettingsChange(settings.copy(showTags = it)) }
            GraphToggleRow("Orphans", settings.showOrphans) { onSettingsChange(settings.copy(showOrphans = it)) }
            GraphToggleRow("Unresolved links", settings.showUnresolved) { onSettingsChange(settings.copy(showUnresolved = it)) }

            HorizontalDivider(color = docTheme.hairlineBorder)

            Text(
                "Color by",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GraphColorMode.entries.forEach { mode ->
                    GraphScopePill(
                        label = mode.label,
                        selected = settings.colorMode == mode,
                        enabled = true,
                        onClick = { onSettingsChange(settings.copy(colorMode = mode)) }
                    )
                }
            }

            GraphToggleRow("Arrows", settings.showArrows) { onSettingsChange(settings.copy(showArrows = it)) }
            GraphSliderRow("Node size", settings.nodeSizeScale, 0.6f..1.6f) {
                onSettingsChange(settings.copy(nodeSizeScale = it))
            }
            GraphSliderRow("Label fade", settings.textFadeThreshold, 0.35f..1.8f) {
                onSettingsChange(settings.copy(textFadeThreshold = it))
            }

            HorizontalDivider(color = docTheme.hairlineBorder)

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Forces",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.bodyTextColor,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onResetForces,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(26.dp)
                ) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Reset", fontSize = 11.sp)
                }
            }

            GraphSliderRow("Center", settings.centerForce, 0.05f..1.0f) {
                onSettingsChange(settings.copy(centerForce = it))
            }
            GraphSliderRow("Repel", settings.repelForce, 0.15f..1.6f) {
                onSettingsChange(settings.copy(repelForce = it))
            }
            GraphSliderRow("Link force", settings.linkForce, 0.10f..1.5f) {
                onSettingsChange(settings.copy(linkForce = it))
            }
            GraphSliderRow("Distance", settings.linkDistance, 55f..220f) {
                onSettingsChange(settings.copy(linkDistance = it))
            }
        }
    }
}

@Composable
private fun GraphToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
            color = docTheme.bodyTextColor,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = docTheme.activePillContent,
                checkedTrackColor = docTheme.linkColor
            )
        )
    }
}

@Composable
private fun GraphSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (range.endInclusive > 10f) "${value.toInt()}" else String.format("%.2f", value),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = docTheme.linkColor,
                activeTrackColor = docTheme.linkColor,
                inactiveTrackColor = docTheme.hairlineBorder
            ),
            modifier = Modifier.height(24.dp)
        )
    }
}
