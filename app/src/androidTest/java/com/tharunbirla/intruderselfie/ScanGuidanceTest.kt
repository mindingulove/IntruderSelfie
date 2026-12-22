package com.tharunbirla.intruderselfie

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ScanGuidanceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun poseAndFeedbackStayAbovePreviewOnCompactScreen() {
        val pose = "Turn to the other side"
        val feedback = "Center your face in the oval."
        compose.setContent {
            Column(Modifier.size(320.dp, 480.dp).padding(horizontal = 20.dp)) {
                Spacer(Modifier.height(73.dp))
                ScanGuidance(2, pose, feedback) {
                    Box(Modifier.aspectRatio(1f).testTag("preview"))
                }
            }
        }
        val preview = compose.onNodeWithTag("preview").assertIsDisplayed().getUnclippedBoundsInRoot()
        for (text in listOf(pose, feedback)) {
            val bounds = compose.onNodeWithText(text).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.bottom <= preview.top)
        }
    }
}
