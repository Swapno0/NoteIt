package com.noteit.app.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.ui.components.parseHexColor

@Composable
internal fun LibraryFolderIcon(tint: Color, modifier: Modifier, filled: Boolean = true) {
    if (filled) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(FolderAspect).folderArtwork(tint))
        }
    } else {
        Icon(Icons.Outlined.Folder, contentDescription = null, tint = tint, modifier = modifier)
    }
}

private const val FolderAspect = 1.22f

private val FolderLabelLineHeight = 15.sp
private val FolderLabelPadding = 10.dp
private const val FolderLabelLines = 2

// Limit luminance under the white label while retaining the chosen hue.
internal fun folderLabelBackground(tint: Color): Color {
    val luminance = tint.luminance()
    if (luminance <= .17f) return tint
    val scale = .17f / luminance
    val linear = tint.convert(ColorSpaces.LinearSrgb)
    return linear.copy(
        red = linear.red * scale,
        green = linear.green * scale,
        blue = linear.blue * scale
    ).convert(tint.colorSpace)
}

private fun Modifier.folderArtwork(tint: Color, labeled: Boolean = false) = drawWithCache {
    val w = size.width
    val h = size.height
    // Inset back with a raised tab, behind a wider pocket that tapers toward the base.
    val back = Path().apply {
        moveTo(.13f * w, .24f * h)
        lineTo(.14f * w, .14f * h)
        cubicTo(.15f * w, .07f * h, .17f * w, .10f * h, .19f * w, .035f * h)
        quadraticTo(.20f * w, 0f, .23f * w, 0f)
        lineTo(.41f * w, 0f)
        cubicTo(.46f * w, 0f, .43f * w, .075f * h, .47f * w, .075f * h)
        lineTo(.81f * w, .075f * h)
        quadraticTo(.87f * w, .075f * h, .87f * w, .15f * h)
        lineTo(.88f * w, .24f * h)
        close()
    }
    val face = Path().apply {
        moveTo(.046f * w, .17f * h)
        lineTo(.954f * w, .17f * h)
        quadraticTo(w, .17f * h, w, .234f * h)
        lineTo(.974f * w, .94f * h)
        quadraticTo(.972f * w, .99f * h, .94f * w, .99f * h)
        lineTo(.06f * w, .99f * h)
        quadraticTo(.028f * w, .99f * h, .026f * w, .94f * h)
        lineTo(0f, .234f * h)
        quadraticTo(0f, .17f * h, .046f * w, .17f * h)
        close()
    }
    val tab = Brush.verticalGradient(
        listOf(lerp(tint, Color.White, .24f), lerp(tint, Color.Black, .28f)), endY = .18f * h
    )
    val base = if (labeled) folderLabelBackground(tint) else tint
    val shadeStart = if (labeled) {
        val labelTop = h - FolderLabelPadding.toPx() - FolderLabelLineHeight.toPx() * FolderLabelLines
        (labelTop / h).coerceIn(.18f, .9f)
    } else .5f
    val pocket = Brush.verticalGradient(
        .17f to lerp(tint, Color.White, .15f),
        shadeStart to base,
        1f to lerp(base, Color.Black, .18f)
    )
    val rim = Stroke(width = .009f * w)
    val edge = if (tint.luminance() < .1f) Color.White else Color.Black
    onDrawBehind {
        drawPath(back, tab)
        drawPath(back, edge.copy(alpha = .14f), style = rim)
        drawPath(face, pocket)
        drawPath(face, edge.copy(alpha = .16f), style = rim)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderTile(
    folder: FolderEntity,
    width: Dp,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val tint = parseHexColor(folder.colorHex).copy(alpha = 1f)
    Box(
        Modifier.width(width).aspectRatio(FolderAspect)
            .clip(RoundedCornerShape(5.dp))
            .folderArtwork(tint, labeled = true)
            .semantics { if (selectionMode) selected = isSelected }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select folder")
    ) {
        Text(
            folder.name,
            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = FolderLabelPadding),
            style = MaterialTheme.typography.labelMedium,
            fontSize = 12.sp,
            lineHeight = FolderLabelLineHeight,
            letterSpacing = 0.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = FolderLabelLines,
            overflow = TextOverflow.Ellipsis
        )
        if (selectionMode) {
            Icon(
                if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
            )
        }
    }
}
