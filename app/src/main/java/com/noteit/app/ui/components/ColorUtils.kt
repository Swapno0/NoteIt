package com.noteit.app.ui.components

import androidx.compose.ui.graphics.Color
import android.graphics.Color as AndroidColor

fun parseHexColor(hex: String, fallback: Color = Color(0xFF4F46E5)): Color {
    return runCatching { Color(AndroidColor.parseColor(hex)) }.getOrDefault(fallback)
}

fun formatRelativeTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return "Never"
    val diff = System.currentTimeMillis() - timestampMs
    val minutes = diff / 60_000L
    return when {
        minutes < 1L -> "Just now"
        minutes < 60L -> "${minutes}m ago"
        minutes < 1440L -> "${minutes / 60L}h ago"
        else -> "${minutes / 1440L}d ago"
    }
}
