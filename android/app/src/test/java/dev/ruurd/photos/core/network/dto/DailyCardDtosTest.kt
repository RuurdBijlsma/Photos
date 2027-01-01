package dev.ruurd.photos.core.network.dto

import dev.ruurd.photos.domain.model.DailyCardType
import dev.ruurd.photos.domain.model.parseDailyCardPayload
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyCardDtosTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun `decodes on_this_day card with full media item fields`() {
        val raw = """
            {
              "id": 1,
              "cardDate": "2026-12-30",
              "cardType": "on_this_day",
              "title": "1 year ago",
              "subtitle": "December 30",
              "thumbnailMediaItemId": "m1",
              "payload": {
                "mediaItems": [
                  {
                    "id": "m1",
                    "ratio": 1.5,
                    "durationMs": 45000,
                    "hasThumbnails": true,
                    "isVideo": true,
                    "width": 1920,
                    "height": 1280,
                    "usePanoramaViewer": false,
                    "takenAtLocal": "2025-12-30T10:15:30"
                  }
                ]
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<DailyCardResponseDto>(raw)
        val parsed = parseDailyCardPayload(DailyCardType.fromWireName(dto.cardType), dto.payload.toString())

        assertEquals(1, dto.id)
        assertEquals("2026-12-30", dto.cardDate)
        assertEquals(1, parsed.mediaItems.size)
        val item = parsed.mediaItems.single()
        assertEquals("m1", item.id)
        assertEquals(45_000L, item.durationMs)
        assertTrue(item.hasThumbnails)
        assertTrue(item.isVideo)
        assertEquals("2025-12-30T10:15:30", item.takenAtLocal)
    }

    @Test
    fun `decodes cluster card omitting takenAtLocal`() {
        val raw = """
            {
              "id": 2,
              "cardType": "cluster",
              "title": "Mountains",
              "thumbnailMediaItemId": "c1",
              "payload": {
                "mediaItems": [
                  {
                    "id": "c1",
                    "ratio": 0.75,
                    "durationMs": null,
                    "hasThumbnails": false,
                    "isVideo": false,
                    "width": 3000,
                    "height": 4000,
                    "usePanoramaViewer": false
                  }
                ]
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<DailyCardResponseDto>(raw)
        val parsed = parseDailyCardPayload(DailyCardType.CLUSTER, dto.payload.toString())

        assertNull(dto.cardDate)
        assertNull(dto.subtitle)
        assertEquals(1, parsed.mediaItems.size)
        assertNull(parsed.mediaItems.single().takenAtLocal)
        assertNull(parsed.mediaItems.single().durationMs)
    }

    @Test
    fun `decodes person_through_the_years card with person metadata`() {
        val raw = """
            {
              "id": 3,
              "cardDate": "2026-12-30",
              "cardType": "person_through_the_years",
              "title": "Ada through the years",
              "thumbnailMediaItemId": "p1",
              "payload": {
                "personId": "person-1",
                "personName": "Ada",
                "mediaItems": [
                  {
                    "id": "p1",
                    "ratio": 1.33,
                    "hasThumbnails": true,
                    "takenAtLocal": "2023-05-01T08:00:00"
                  }
                ]
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<DailyCardResponseDto>(raw)
        val parsed = parseDailyCardPayload(DailyCardType.PERSON_THROUGH_THE_YEARS, dto.payload.toString())

        assertEquals("person-1", parsed.personId)
        assertEquals("Ada", parsed.personName)
        assertEquals("p1", parsed.mediaItems.single().id)
    }

    @Test
    fun `decodes estimatr card rounds preview and large durationMs`() {
        val raw = """
            {
              "id": 4,
              "cardDate": "2026-12-30",
              "cardType": "estimatr",
              "title": "Location Estimatr",
              "thumbnailMediaItemId": "e1",
              "payload": {
                "areaKm2": 120.5,
                "rounds": [
                  {
                    "mediaItem": {
                      "id": "e1",
                      "ratio": 1.77,
                      "durationMs": 3000000000,
                      "hasThumbnails": true,
                      "isVideo": false,
                      "width": 1920,
                      "height": 1080,
                      "takenAtLocal": "2024-06-01T12:00:00"
                    },
                    "latitude": 52.37,
                    "longitude": 4.91
                  }
                ]
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<DailyCardResponseDto>(raw)
        val parsed = parseDailyCardPayload(DailyCardType.ESTIMATR, dto.payload.toString())

        assertTrue(parsed.mediaItems.isEmpty())
        assertEquals(1, parsed.estimatrRoundItems.size)
        val item = parsed.estimatrRoundItems.single()
        assertEquals("e1", item.id)
        assertEquals(3_000_000_000L, item.durationMs)
        assertEquals(Int.MAX_VALUE, item.toRemoteMediaSeed().durationMs)
    }
}
