package com.kiku.app.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.kiku.app.ui.components.SwipeConversation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SwipeConversationTest {
    @get:Rule val screen = createComposeRule()

    @Test fun verticalAndShortGesturesNeverTriggerActions() {
        var actions = ""
        screen.setContent {
            FixtureWindow {
                SwipeConversation("item", false, { actions += "A" }, { actions += "D" }) {
                    Text("Meeting", Modifier.fillMaxWidth().height(130.dp).testTag("swipe-child"))
                }
            }
        }
        val node = screen.onNodeWithTag("swipe-child")
        node.performTouchInput { swipeUp() }
        node.performTouchInput { swipeRight(startX = width * .35f, endX = width * .44f) }
        screen.runOnIdle { assertEquals("", actions) }
        node.performTouchInput { swipeRight() }
        screen.runOnIdle { assertEquals("A", actions) }
        node.performTouchInput { swipeLeft() }
        screen.runOnIdle { assertEquals("AD", actions) }
    }
}
