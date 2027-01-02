package dev.ruurd.photos.features.search

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatSelectionSummaryTest {
    @Test
    fun `empty names fall back to the empty label`() {
        assertEquals("Any country", formatSelectionSummary(emptyList(), "Any country"))
    }

    @Test
    fun `a single name is shown as-is`() {
        assertEquals("Spain", formatSelectionSummary(listOf("Spain"), "Any country"))
    }

    @Test
    fun `all names are joined so the row can show as much as fits`() {
        assertEquals(
            "Spain, France, Peru",
            formatSelectionSummary(listOf("Spain", "France", "Peru"), "Any country"),
        )
    }

    @Test
    fun `unresolved selections fall back to the count label`() {
        assertEquals(
            "3 people",
            formatSelectionSummary(emptyList(), "3 people"),
        )
    }
}
