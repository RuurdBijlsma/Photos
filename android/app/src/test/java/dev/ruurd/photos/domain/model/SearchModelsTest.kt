package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.core.network.dto.SearchSortBy
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SearchModelsTest {

    @Test
    fun `blank query and negativeQuery normalize to null`() {
        val request = SearchQueryRequest(
            text = "   \t  ",
            filters = SearchFilters(negativeQuery = "  "),
        )

        assertNull(request.normalizedText())
        assertNull(request.filters.normalizedNegativeQuery())
        assertFalse(request.filters.hasActiveFilters)
        assertTrue(request.isEmpty)
        assertFalse(request.isFilterOnlyBrowse)
    }

    @Test
    fun `isFilterOnlyBrowse forces Date sort`() {
        val request = SearchQueryRequest(
            text = "  ",
            filters = SearchFilters(mediaType = SearchMediaType.Video),
            sortBy = SearchSortBy.Relevancy,
        )

        assertTrue(request.isFilterOnlyBrowse)
        assertFalse(request.isEmpty)
        assertEquals(SearchSortBy.Date, request.effectiveSortBy)

        val withText = request.copy(text = "cat")
        assertFalse(withText.isFilterOnlyBrowse)
        assertEquals(SearchSortBy.Relevancy, withText.effectiveSortBy)

        val withSimilar = request.copy(similarIds = persistentListOf("id1"))
        assertFalse(withSimilar.isFilterOnlyBrowse)
        assertTrue(withSimilar.isSimilarMode)
        assertEquals(SearchSortBy.Relevancy, withSimilar.effectiveSortBy)
    }

    @Test
    fun `toStartIsoUtc and toEndIsoUtc respect month and day granularities`() {
        val monthFilters = SearchFilters(
            startDate = LocalDate.of(2024, 2, 14),
            endDate = LocalDate.of(2024, 2, 3),
            startGranularity = DateFilterGranularity.MONTH,
            endGranularity = DateFilterGranularity.MONTH,
        )
        assertEquals("2024-02-01T00:00:00Z", monthFilters.toStartIsoUtc())
        assertEquals("2024-02-29T23:59:59.999Z", monthFilters.toEndIsoUtc())

        val dayFilters = SearchFilters(
            startDate = LocalDate.of(2024, 5, 10),
            endDate = LocalDate.of(2024, 5, 20),
            startGranularity = DateFilterGranularity.DAY,
            endGranularity = DateFilterGranularity.DAY,
        )
        assertEquals("2024-05-10T00:00:00Z", dayFilters.toStartIsoUtc())
        assertEquals("2024-05-20T23:59:59.999Z", dayFilters.toEndIsoUtc())
    }

    @Test
    fun `activeFilterCount counts active filter categories and selections`() {
        assertEquals(0, SearchFilters().activeFilterCount)

        val active = SearchFilters(
            startDate = LocalDate.of(2024, 1, 1),
            endDate = LocalDate.of(2024, 1, 31),
            mediaType = SearchMediaType.Panorama,
            personIds = persistentListOf("p1", "p2"),
            countryCodes = persistentListOf("NL"),
            negativeQuery = "dog",
        )
        assertTrue(active.hasActiveFilters)
        assertEquals(6, active.activeFilterCount)
        assertEquals("p1,p2", active.normalizedPersonIds())
        assertEquals("NL", active.normalizedCountryCodes())
    }
}
