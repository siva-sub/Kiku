package com.kiku.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.MeetingLanguage
import com.kiku.app.ui.now.MeetingLanguagesSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MeetingLanguagesUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `language verification starts checked and opt out keeps Mandarin selected`() {
        val selected = setOf(MeetingLanguage.MANDARIN)
        var saved: Pair<Set<MeetingLanguage>, Boolean?>? = null
        compose.setContent {
            FixtureWindow {
                MeetingLanguagesSheet(selected, true, { languages, amber -> saved = languages to amber }, {})
            }
        }
        val toggle = compose.onNodeWithTag("ambernet-language-check")
        toggle.performScrollTo().assertIsDisplayed().assertIsOn().performClick().assertIsOff()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithTag("meeting-language-zh").performScrollTo().assertIsOn()
        compose.onNodeWithTag("meeting-languages-save").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(selected to false, saved) }
    }
}
