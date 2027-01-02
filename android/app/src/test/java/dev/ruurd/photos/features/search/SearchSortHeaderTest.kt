package dev.ruurd.photos.features.search

import dev.ruurd.photos.core.network.dto.SearchSortBy
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchSortHeaderTest {
    @Test
    fun `relevancy is labelled Most relevant`() {
        assertEquals("Most relevant", sortHeaderLabel(SearchSortBy.Relevancy))
    }

    @Test
    fun `date is labelled Most recent`() {
        assertEquals("Most recent", sortHeaderLabel(SearchSortBy.Date))
    }
}
