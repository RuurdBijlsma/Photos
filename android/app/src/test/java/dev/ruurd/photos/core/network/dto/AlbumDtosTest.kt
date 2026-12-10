package dev.ruurd.photos.core.network.dto

import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.domain.model.parseServerTimestampMs
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDtosTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = true
    }

    @Test
    fun `CreateAlbumRequestDto always encodes the fields the server requires`() {
        // `encodeDefaults = false` drops defaulted fields, and the server 422s on a missing
        // isPublic/mediaItemIds, so these must stay non-defaulting.
        assertEquals(
            """{"name":"Trip","isPublic":false,"mediaItemIds":[]}""",
            json.encodeToString(
                CreateAlbumRequestDto.serializer(),
                CreateAlbumRequestDto(
                    name = "Trip",
                    isPublic = false,
                    mediaItemIds = emptyList(),
                ),
            ),
        )
    }

    @Test
    fun `UpdateAlbumRequestDto omits ignored fields and encodes SetNull explicitly`() {
        assertEquals(
            "{}",
            json.encodeToString(UpdateAlbumRequestDto.serializer(), UpdateAlbumRequestDto()),
        )

        assertEquals(
            """{"description":null,"thumbnailId":"c1"}""",
            json.encodeToString(
                UpdateAlbumRequestDto.serializer(),
                UpdateAlbumRequestDto(
                    description = PatchField.SetNull,
                    thumbnailId = PatchField.Value("c1"),
                ),
            ),
        )

        assertEquals(
            """{"name":"Summer","isPublic":true}""",
            json.encodeToString(
                UpdateAlbumRequestDto.serializer(),
                UpdateAlbumRequestDto(name = "Summer", isPublic = true),
            ),
        )
    }

    @Test
    fun `AlbumSort and AddCollaboratorRequest serialize as PascalCase and parse case-insensitively`() {
        val reorder = ReorderMediaRequestDto(
            mediaItemIds = listOf("a1", "b2"),
            sortMode = AlbumSort.DateDesc,
        )
        assertEquals(
            """{"mediaItemIds":["a1","b2"],"sortMode":"DateDesc"}""",
            json.encodeToString(ReorderMediaRequestDto.serializer(), reorder),
        )

        val addCollab = AddCollaboratorRequestDto(
            userId = 7,
            role = AlbumRole.Contributor,
        )
        assertEquals(
            """{"userId":7,"role":"Contributor"}""",
            json.encodeToString(AddCollaboratorRequestDto.serializer(), addCollab),
        )

        assertEquals(AlbumRole.Owner, AlbumRole.fromWire("owner"))
        assertEquals(AlbumRole.Contributor, AlbumRole.fromWire("Contributor"))
        assertEquals(AlbumRole.Viewer, AlbumRole.fromWire("VIEWER"))
        assertNull(AlbumRole.fromWire("unknown"))

        assertEquals(AlbumSort.AddedDesc, AlbumSort.fromWire("addedDesc"))
        assertEquals(AlbumSort.None, AlbumSort.fromWire("None"))
        assertEquals(AlbumSort.DateAsc, AlbumSort.fromWire(null))
    }

    @Test
    fun `UserAlbumDto deserializes flattened UserAlbum response`() {
        val payload = """
            {
                "id": "alb1234567",
                "ownerId": 1,
                "name": "Vacation",
                "thumbnailId": "thumb1",
                "description": null,
                "isPublic": true,
                "sortMode": "AddedDesc",
                "mediaCount": 14,
                "latestMediaItemTimestamp": "2026-08-12T10:15:30Z",
                "earliestMediaItemTimestamp": "2026-08-01T09:00:00Z",
                "createdAt": "2026-08-01T08:00:00Z",
                "updatedAt": "2026-08-12T11:00:00Z",
                "userRole": "Contributor"
            }
        """.trimIndent()

        val dto = json.decodeFromString(UserAlbumDto.serializer(), payload)

        assertEquals("alb1234567", dto.id)
        assertEquals(1, dto.ownerId)
        assertEquals("Vacation", dto.name)
        assertEquals("thumb1", dto.thumbnailId)
        assertNull(dto.description)
        assertTrue(dto.isPublic)
        assertEquals(AlbumSort.AddedDesc, dto.sortMode)
        assertEquals(14, dto.mediaCount)
        assertEquals(AlbumRole.Contributor, dto.userRole)
    }

    @Test
    fun `query enum wire values match server camelCase and lowercase conventions`() {
        assertEquals("updatedAt", AlbumSortField.UpdatedAt.toString())
        assertEquals("latestPhoto", AlbumSortField.LatestPhoto.toString())
        assertEquals("name", AlbumSortField.Name.toString())
        assertEquals("desc", SortDirection.Desc.toString())
        assertEquals("asc", SortDirection.Asc.toString())
    }

    @Test
    fun `parseServerTimestampMs parses RFC3339 and Rust DateTime to_string formats`() {
        val rfc = parseServerTimestampMs("2026-05-03T17:04:05Z")
        val rustUtc = parseServerTimestampMs("2026-05-03 17:04:05 UTC")

        assertEquals(rfc, rustUtc)
        assertNull(parseServerTimestampMs("not-a-timestamp"))
        assertNull(parseServerTimestampMs(" "))
    }
}
