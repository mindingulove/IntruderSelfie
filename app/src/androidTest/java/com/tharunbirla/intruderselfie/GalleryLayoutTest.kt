package com.tharunbirla.intruderselfie

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GalleryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lastPartialRowClearsNavigation() {
        compose.setContent {
            Box(Modifier.size(320.dp, 420.dp).testTag("screen")) {
                LazyVerticalGrid(GridCells.Fixed(3),
                    modifier = Modifier.galleryViewport(PaddingValues(bottom = 80.dp)).testTag("grid"),
                    contentPadding = galleryPadding(16.dp, 8.dp)) {
                    items(31) { Box(Modifier.fillMaxWidth().aspectRatio(1f).testTag("photo-$it")) }
                }
            }
        }
        compose.onNodeWithTag("grid").performScrollToIndex(30)
        val screen = compose.onNodeWithTag("screen").getUnclippedBoundsInRoot()
        val last = compose.onNodeWithTag("photo-30").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(last.bottom <= screen.bottom - 80.dp - 31.dp)
    }
}
