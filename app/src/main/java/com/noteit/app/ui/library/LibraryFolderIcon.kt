package com.noteit.app.ui.library

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp

/** Rounded tab, paper edge and front pocket. All geometry scales with the icon. */
@Composable
internal fun LibraryFolderIcon(tint: Color, modifier: Modifier) {
    Spacer(modifier.drawWithCache {
        val u = size.minDimension / 24f
        val back = Path().apply {
            moveTo(1f * u, 8f * u)
            quadraticTo(1f * u, 3f * u, 4.5f * u, 3f * u)
            lineTo(9f * u, 3f * u)
            cubicTo(11f * u, 3f * u, 11f * u, 5.5f * u, 13f * u, 5.5f * u)
            lineTo(20f * u, 5.5f * u)
            quadraticTo(23f * u, 5.5f * u, 23f * u, 9f * u)
            lineTo(23f * u, 15f * u)
            lineTo(u, 15f * u)
            close()
        }
        val shadow = lerp(tint, Color.Black, 0.18f)
        val paper = lerp(tint, Color.White, 0.82f)
        onDrawBehind {
            drawPath(back, shadow)
            drawRoundRect(paper, Offset(2.5f*u, 7f*u), Size(19f*u, 8f*u), CornerRadius(1.6f*u))
            drawRoundRect(tint, Offset(u, 8.5f*u), Size(22f*u, 12.5f*u), CornerRadius(2.8f*u))
        }
    })
}
