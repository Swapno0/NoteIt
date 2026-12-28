package com.noteit.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.noteit.app.ui.theme.SuccessGreen
import com.noteit.app.ui.theme.WarningAmber

@Composable
internal fun SyncStatusDot(synced: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.size(9.dp)
            .background(if (synced) SuccessGreen else WarningAmber, CircleShape)
            .border(1.dp, Color.White, CircleShape)
            .semantics { contentDescription = if (synced) "Synced" else "Not synced" }
    )
}
