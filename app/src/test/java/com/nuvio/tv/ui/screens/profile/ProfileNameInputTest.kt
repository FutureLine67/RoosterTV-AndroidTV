package com.nuvio.tv.ui.screens.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileNameInputTest {
    private val limit = "a".repeat(32)
    private val inherited = limit + "b".repeat(13)

    @Test fun accepts32CharactersButRejects33() {
        assertEquals(limit, editProfileName("", limit))
        assertEquals(limit, editProfileName(limit, limit + "c"))
        assertEquals("", editProfileName("", limit + "c"))
    }

    @Test fun backspaceCanShortenAnInherited45CharacterNameToTheLimit() {
        var current = inherited
        for (length in 44 downTo 32) {
            current = editProfileName(current, current.dropLast(1))
            assertEquals(inherited.take(length), current)
        }
        assertEquals(limit, editProfileName(current, limit + "b"))
    }

    @Test fun permitsDeletionInTheMiddleAndReplacingAllWithAValidName() {
        val shorter = inherited.removeRange(30, 34)
        assertEquals(shorter, editProfileName(inherited, shorter))
        assertEquals("New name", editProfileName(inherited, "New name"))
        assertEquals("", editProfileName(inherited, ""))
    }

    @Test fun preservesLegacyNamesWithoutAllowingNewOversizeValues() {
        assertEquals(inherited, editProfileName(inherited, inherited))
        assertEquals(inherited, editProfileName(inherited, inherited + "c"))
        assertEquals(inherited, editProfileName(inherited, "c".repeat(45)))
        assertEquals(inherited, editProfileName(inherited, "c".repeat(44)))
    }
}
