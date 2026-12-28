package com.nuvio.tv.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePolicyTest {
    private val defaults = setOf("https://v3-cinemeta.strem.io", "https://opensubtitles-v3.strem.io")

    @Test fun builtInMetadataAndSubtitlesAreNotSources() {
        assertFalse(hasMediaSource(false, false, false, true, false, emptyList(), defaults))
        assertFalse(hasMediaSource(false, false, false, true, false, defaults.map { "$it/manifest.json" }, defaults))
        assertFalse(hasMediaSource(false, false, false, false, true, listOf("https://provider"), defaults))
    }

    @Test fun disabledAndHiddenSourcesDoNotBypassSetup() {
        assertFalse(usablePlaylist(false, true, true, true))
        assertFalse(usablePlaylist(true, false, true, true))
        assertFalse(usablePlaylist(true, true, false, false))
        assertTrue(usablePlaylist(true, true, true, false))
        assertTrue(usablePlaylist(true, true, false, true))
        val custom = "https://provider/manifest.json?token=test"
        val disabled = mapOf("https://provider?token=test" to false)
        assertFalse(hasMediaSource(false, false, false, true, false, listOf(custom), defaults, disabled))
        assertFalse(hasMediaSource(false, false, false, true, false, defaults.map { "$it/manifest.json?lang=en" }, defaults))
    }

    @Test fun anyConfiguredMediaProviderCountsEvenBeforeDownloadsFinish() {
        assertTrue(hasMediaSource(true, false, false, false, false, emptyList(), defaults))
        assertTrue(hasMediaSource(false, true, false, false, false, emptyList(), defaults))
        assertTrue(hasMediaSource(false, false, true, false, false, emptyList(), defaults))
        assertTrue(hasMediaSource(false, false, false, true, true, emptyList(), defaults))
        assertTrue(hasMediaSource(false, false, false, true, false, listOf("https://provider"), defaults))
    }

    @Test fun guestAndConfiguredAccountsDoNotWaitForSync() {
        assertEquals(true, sourceSetupDecision(false, null, 1, false, null, null))
        assertEquals(false, sourceSetupDecision(true, null, 1, false, null, null))
        assertEquals(false, sourceSetupDecision(true, "a", 2, false, null, null))
    }

    @Test fun signedInEmptyRequiresAllChecksForCurrentAccountAndProfile() {
        assertNull(sourceSetupDecision(false, "a", 2, false, "a" to 2, "a"))
        assertNull(sourceSetupDecision(false, "a", 2, true, "a" to 1, "a"))
        assertNull(sourceSetupDecision(false, "a", 2, true, null, "a"))
        assertNull(sourceSetupDecision(false, "a", 2, true, "a" to 2, "b"))
        assertEquals(true, sourceSetupDecision(false, "a", 2, true, "a" to 2, "a"))
    }
}
