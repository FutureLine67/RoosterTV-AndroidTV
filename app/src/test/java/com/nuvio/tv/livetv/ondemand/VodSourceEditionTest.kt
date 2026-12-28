package com.nuvio.tv.livetv.ondemand

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodSourceEditionTest {
    @Test fun `Arrow language editions remain eligible under the same title`() {
        val editions = mapOf(
            "Arrow (US)_msub" to "Multilingual subtitles",
            "Arrow (2012)-MULTI" to "Multilingual edition",
            "Arrow-fr" to "French",
            "Arrow-eng" to "English",
            "Arrow (2012) ES" to "Spanish",
            "Arrow (2012)_DE" to "German",
            "Arrow -SC" to "Nordic edition",
            "Arrow-it" to "Italian",
            "Arrow -PL" to "Polish"
        )
        val keys = VodSourceEdition.normalizedKeys("arrow").toSet() + "arrow"
        editions.forEach { (title, label) ->
            assertEquals(title, label, VodSourceEdition.label(title))
            assertEquals(title, "arrow", OnDemandDatabase.normalize(requireNotNull(VodSourceEdition.baseTitle(title))))
            assertTrue(title, OnDemandDatabase.normalize(title) in keys)
        }
    }

    @Test fun `similar titles do not become editions of Arrow`() {
        assertNull(VodSourceEdition.baseTitle("Arrowhead"))
        assertEquals("backarrow", OnDemandDatabase.normalize(requireNotNull(VodSourceEdition.baseTitle("Back Arrow-eng"))))
    }
}
