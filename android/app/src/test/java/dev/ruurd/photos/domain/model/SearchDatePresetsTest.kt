package dev.ruurd.photos.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class SearchDatePresetsTest {
    @Test
    fun `this year covers january 1 to december 31 of current year`() {
        assertEquals(
            LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 12, 31),
            SearchDatePreset.THIS_YEAR.range(LocalDate.of(2026, 6, 15)),
        )
    }

    @Test
    fun `last year handles january boundary`() {
        assertEquals(
            LocalDate.of(2025, 1, 1) to LocalDate.of(2025, 12, 31),
            SearchDatePreset.LAST_YEAR.range(LocalDate.of(2026, 1, 1)),
        )
    }
}
