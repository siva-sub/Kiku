package com.kiku.app.capture

import com.kiku.core.CaptureAppIdentity
import com.kiku.core.ResolvedCaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCaptureRulesTest {

    private val usages = listOf(1, 2, 3)

    @Test
    fun `all eligible keeps every usage and no uid filter`() {
        val rules = PlaybackCaptureRules.of(ResolvedCaptureScope.AllEligible, usages)
        assertEquals(usages, rules.usages)
        assertTrue(rules.matchesAllUids)
        assertNull(rules.uidCount)
    }

    @Test
    fun `selected apps add one include uid per distinct frozen uid`() {
        val scope = ResolvedCaptureScope.SelectedApps(
            listOf(
                CaptureAppIdentity("com.example.one", 10_001),
                CaptureAppIdentity("com.example.two", 10_001),
                CaptureAppIdentity("com.example.three", 10_002)
            )
        )
        val rules = PlaybackCaptureRules.of(scope, usages)
        assertEquals(listOf(10_001, 10_002), rules.uids)
        assertEquals(2, rules.uidCount)
        assertEquals(usages, rules.usages)
    }

    @Test
    fun `the log marker carries a uid count not package names`() {
        assertEquals(
            "playback=STARTED usage=USAGE_MEDIA,USAGE_GAME,USAGE_UNKNOWN uids=all",
            CaptureLog.playbackStartLine("USAGE_MEDIA,USAGE_GAME,USAGE_UNKNOWN", null)
        )
        val selected = CaptureLog.playbackStartLine("USAGE_MEDIA,USAGE_GAME,USAGE_UNKNOWN", 2)
        assertEquals("playback=STARTED usage=USAGE_MEDIA,USAGE_GAME,USAGE_UNKNOWN uids=2", selected)
        assertTrue("the marker leaked a package name", !selected.contains("com."))
    }
}
