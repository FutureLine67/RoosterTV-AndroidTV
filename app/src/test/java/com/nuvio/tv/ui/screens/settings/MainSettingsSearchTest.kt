package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainSettingsSearchTest {
    @Test
    fun `a title match outranks subtitle and breadcrumb matches`() {
        val actual = SettingsSearchResult(SettingsCategory.CONTENT_DISCOVERY, "Hidden Groups", "Live TV › Setup")
        val related = SettingsSearchResult(SettingsCategory.SPORTS, "Preferred Channels", "Sports", "Filter by hidden groups")
        assertEquals(listOf(actual, related), findSettings(listOf(related, actual), "  Hidden  Groups "))
        assertTrue(findSettings(listOf(related, actual), "  ").isEmpty())
    }

    @Test
    fun `guide clock result retains its live tab and section`() {
        val catalogue = settingsSearchCatalogue(mapOf(SettingsCategory.CONTENT_DISCOVERY to "Content & Discovery"), false) { id ->
            when (id) {
                R.string.iptv_settings_24_hour_clock -> "24-hour clock"
                R.string.settings_iptv_title -> "IPTV"
                R.string.iptv_settings_guide -> "Guide"
                else -> "resource $id"
            }
        }
        val result = findSettings(catalogue, "24-hour clock").single()
        assertEquals("Content & Discovery › IPTV › Guide", result.breadcrumb)
        assertEquals(SettingsSearchDestination(SettingsCategory.CONTENT_DISCOVERY, "layout", LiveTvPage.GUIDE), result.destination)
        assertTrue(catalogue.all { it.category == SettingsCategory.CONTENT_DISCOVERY })
    }
}
