package com.nuvio.tv.livetv.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ProviderImportTest {
    @Test fun boundsWrongEndpointEvenWithoutNewlines() {
        val malformed = "x".repeat(300_000)
        assertFailsWith<java.io.IOException> { malformed.reader().playlistLines().toList() }
        assertEquals(listOf("one", "two", "three"), "one\r\ntwo\rthree".reader().playlistLines().toList())
        val split = "a".repeat(8192)
        assertEquals(listOf(split, "B"), "$split\r\nB".reader().playlistLines().toList())
    }

    @Test fun duplicateNamesRemainStableIncludingLiteralSuffixes() {
        val keys = hashSetOf("News#2")
        val cursors = hashMapOf<String, Int>()
        assertEquals("News", uniqueChannelKey("News", keys, cursors))
        assertEquals("News#3", uniqueChannelKey("News", keys, cursors))
        repeat(10_000) { uniqueChannelKey("News", keys, cursors) }
        assertEquals(10003, keys.size)
        assertEquals(10004, cursors["News"])
    }

    @Test fun firstLoadIsExclusiveAndReleasedOnFailure() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch {
            assertFailsWith<java.io.IOException> {
                ProviderImport.run(true, "Channels") {
                    entered.complete(Unit)
                    release.await()
                    throw java.io.IOException()
                }
            }
        }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            ProviderImport.run(true, "Movies") { ProviderImport.current.value }
        }
        assertFalse(second.isCompleted)
        assertEquals("Channels", ProviderImport.current.value)
        release.complete(Unit)
        first.join()
        assertEquals("Movies", second.await())
        assertNull(ProviderImport.current.value)
    }
}
