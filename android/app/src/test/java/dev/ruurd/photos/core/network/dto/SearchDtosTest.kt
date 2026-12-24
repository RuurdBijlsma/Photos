package dev.ruurd.photos.core.network.dto

import dev.ruurd.photos.domain.model.SearchCountryFilter
import dev.ruurd.photos.domain.model.SearchPersonFilter
import dev.ruurd.photos.domain.model.toDomain
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

class SearchDtosTest {

    @Test
    fun `toDomain maps reversed people and countries tuple orders accurately`() {
        val dto = SearchFilterRangesDto(
            availableMonths = listOf("2024-05-01", "2024-03-01", "2024-05-15"),
            people = listOf(
                listOf("Ada Lovelace", "person-1"),
                listOf("Grace Hopper", "person-2"),
            ),
            countries = listOf(
                listOf("NL", "Netherlands"),
                listOf("DE", "Germany"),
            ),
        )

        val domain = dto.toDomain()

        assertEquals(
            listOf(YearMonth.of(2024, 3), YearMonth.of(2024, 5)),
            domain.availableMonths,
        )
        assertEquals(
            listOf(
                SearchPersonFilter(id = "person-1", name = "Ada Lovelace"),
                SearchPersonFilter(id = "person-2", name = "Grace Hopper"),
            ),
            domain.people,
        )
        assertEquals(
            listOf(
                SearchCountryFilter(code = "NL", name = "Netherlands"),
                SearchCountryFilter(code = "DE", name = "Germany"),
            ),
            domain.countries,
        )
    }

    @Test
    fun `toDomain skips malformed months and short or blank tuple entries`() {
        val dto = SearchFilterRangesDto(
            availableMonths = listOf("not-a-date", "2024-06", "2024-07-01"),
            people = listOf(
                listOf("OnlyName"),
                listOf("", "p-empty-name"),
                listOf("EmptyId", "  "),
                listOf(" Valid ", " p-valid "),
            ),
            countries = listOf(
                emptyList(),
                listOf("US"),
                listOf("  ", "BlankCode"),
                listOf("JP", " "),
                listOf(" FR ", " France "),
            ),
        )

        val domain = dto.toDomain()

        assertEquals(listOf(YearMonth.of(2024, 7)), domain.availableMonths)
        assertEquals(listOf(SearchPersonFilter(id = "p-valid", name = "Valid")), domain.people)
        assertEquals(listOf(SearchCountryFilter(code = "FR", name = "France")), domain.countries)
    }
}
