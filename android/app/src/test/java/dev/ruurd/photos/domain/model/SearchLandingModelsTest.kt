package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.dto.SearchMediaType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class SearchLandingModelsTest {
    @Test
    fun `landing people drops unnamed people and keeps order`() {
        val people = persistentListOf(
            Person("p1", "Alice", 10, "c1", persistentListOf()),
            Person("p2", null, 5, "c2", persistentListOf()),
            Person("p3", "Bob", 3, null, persistentListOf()),
            Person("p4", "   ", 1, null, persistentListOf()),
        )
        assertEquals(listOf("p1", "p3"), landingPeopleFrom(people, max = 20).map { it.id })
    }

    @Test
    fun `landing people caps at max`() {
        val people = (1..5)
            .map { Person("p$it", "Person $it", it, null, persistentListOf()) }
            .toImmutableList()
        assertEquals(listOf("p1", "p2"), landingPeopleFrom(people, max = 2).map { it.id })
    }

    @Test
    fun `month label uses full month name and year`() {
        assertEquals("December 2025", searchMonthLabel(YearMonth.of(2025, 12)))
    }

    @Test
    fun `month filter covers whole month`() {
        assertEquals(
            SearchFilters(
                startDate = LocalDate.of(2025, 12, 1),
                endDate = LocalDate.of(2025, 12, 31),
            ),
            searchMonthFilter(YearMonth.of(2025, 12)),
        )
    }

    @Test
    fun `media type filter maps video and panorama`() {
        assertEquals(
            SearchFilters(mediaType = SearchMediaType.Video),
            mediaTypeFilters(SearchMediaType.Video),
        )
        assertEquals(
            SearchFilters(mediaType = SearchMediaType.Panorama),
            mediaTypeFilters(SearchMediaType.Panorama),
        )
    }
}
