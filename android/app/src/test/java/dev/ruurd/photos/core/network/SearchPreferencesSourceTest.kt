package dev.ruurd.photos.core.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchPreferencesSourceTest {

    @Test
    fun `history trims, deduplicates case-insensitively, keeps newest first, and caps at 200`() = runTest {
        val store = InMemorySearchPreferencesSource()

        store.recordHistory("  sunset  ")
        store.recordHistory("   ")
        store.recordHistory("beach")
        store.recordHistory("SUNSET")

        assertEquals(listOf("SUNSET", "beach"), store.history.value)

        repeat(210) { idx ->
            store.recordHistory("query-$idx")
        }
        assertEquals(200, store.history.value.size)
        assertEquals("query-209", store.history.value.first())
        assertEquals("query-10", store.history.value.last())
    }

    @Test
    fun `removeHistoryItem, clearHistory, setPlaceholder, and clearAll update state`() = runTest {
        val store = InMemorySearchPreferencesSource()
        store.recordHistory("Alpha")
        store.recordHistory("Beta")
        store.setPlaceholder("  mountain lake  ")

        assertEquals("mountain lake", store.placeholderSuggestion.value)

        store.removeHistoryItem("alpha")
        assertEquals(listOf("Beta"), store.history.value)

        store.clearHistory()
        assertEquals(emptyList<String>(), store.history.value)
        assertEquals("mountain lake", store.placeholderSuggestion.value)

        store.recordHistory("Gamma")
        store.clearAll()
        assertEquals(emptyList<String>(), store.history.value)
        assertNull(store.placeholderSuggestion.value)
    }
}
