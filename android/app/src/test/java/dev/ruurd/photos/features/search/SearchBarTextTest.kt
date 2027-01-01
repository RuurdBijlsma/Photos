package dev.ruurd.photos.features.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBarTextTest {
    @Test
    fun `placeholder quotes trimmed suggestion`() {
        assertEquals("Search “colourful sunsets”", searchPlaceholderText("  colourful sunsets "))
    }

    @Test
    fun `placeholder falls back when suggestion is blank or null`() {
        assertEquals("Search photos", searchPlaceholderText(null))
        assertEquals("Search photos", searchPlaceholderText("   "))
    }
}
