package com.noteit.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.noteit.app.ui.library.folderLabelBackground
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderContrastTest {
    @Test
    fun whiteLabelsRemainReadableAcrossCustomFolderColors() {
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val tint = Color(r, g, b)
            val face = folderLabelBackground(tint).luminance()
            val contrast = (Color.White.luminance() + .05f) / (face + .05f)
            assertTrue("Folder rgb($r, $g, $b) has contrast $contrast", contrast >= 4.5f)
        }
    }
}
