package com.nuvio.tv.livetv.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Guide and VOD use independent workers. Give their large download/parse stages a
 * single permit even for manual refreshes. Never hold the permit awaiting playback. */
internal object ProviderImport {
    private val permit = Mutex()
    private val initial = MutableStateFlow<String?>(null)
    val current = initial.asStateFlow()

    suspend fun <T> run(first: Boolean, label: String, work: suspend () -> T): T =
        permit.withLock {
            if (first) initial.value = label
            try {
                work()
            } finally {
                initial.value = null
            }
        }
}
