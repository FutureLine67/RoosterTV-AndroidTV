package com.nuvio.tv.livetv.ondemand

import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDemandDeviceLanguageTest {
    private val french = source("French", audio = "fra")
    private val english = source("English", audio = "eng")
    private val englishCatalog = source("English catalog", catalog = "English")
    private val unknown = source("Unknown")
    private val addon = source("Addon", addon = "Example addon")

    @Test fun `device audio leads the provider sources without displacing another addon`() {
        assertEquals(
            listOf(english, addon, englishCatalog, french, unknown),
            OnDemandStreams.preferDeviceLanguage(
                listOf(french, addon, unknown, english, englishCatalog), "en-US"
            )
        )
    }

    @Test fun `autoplay needs reported device audio for On Demand streams`() {
        assertTrue(OnDemandStreams.canAutoPlay(english, "en"))
        assertFalse(OnDemandStreams.canAutoPlay(french, "en"))
        assertFalse(OnDemandStreams.canAutoPlay(englishCatalog, "en"))
        assertFalse(OnDemandStreams.canAutoPlay(unknown, "en"))
        assertTrue(OnDemandStreams.canAutoPlay(addon, "en"))
    }

    private fun source(name: String, audio: String? = null, catalog: String? = null, addon: String = OnDemandStreams.GROUP_NAME) =
        Stream(name, null, null, null, null, null, null, null, null, addon, null,
            onDemandAudioLanguage = audio, onDemandCatalogLanguage = catalog)
}
