package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeopleDtosTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = true
    }

    @Test
    fun `UpdatePersonRequestDto omits ignored fields and encodes nulls and values`() {
        assertEquals(
            "{}",
            json.encodeToString(UpdatePersonRequestDto.serializer(), UpdatePersonRequestDto()),
        )
        assertEquals(
            """{"name":null,"faceThumbId":null}""",
            json.encodeToString(
                UpdatePersonRequestDto.serializer(),
                UpdatePersonRequestDto(
                    name = PatchField.SetNull,
                    faceThumbId = PatchField.SetNull,
                ),
            ),
        )
        assertEquals(
            """{"name":"Ada","faceThumbId":"cluster-1"}""",
            json.encodeToString(
                UpdatePersonRequestDto.serializer(),
                UpdatePersonRequestDto(
                    name = PatchField.Value("Ada"),
                    faceThumbId = PatchField.Value("cluster-1"),
                ),
            ),
        )
    }

    @Test
    fun `MergePersonRequestDto encodes targetPersonId in camelCase`() {
        assertEquals(
            """{"targetPersonId":"p2"}""",
            json.encodeToString(
                MergePersonRequestDto.serializer(),
                MergePersonRequestDto(targetPersonId = "p2"),
            ),
        )
    }

    @Test
    fun `MediaItemWithAlbumsDto decodes snake_case people and defaults to empty`() {
        val payload = """
            {
                "media_item": {"id": "c1"},
                "albums": [],
                "people": [
                    {"id": "p1", "name": "Ada", "face_thumb_id": "cluster-1"},
                    {"id": "p2"}
                ]
            }
        """.trimIndent()

        val dto = json.decodeFromString(MediaItemWithAlbumsDto.serializer(), payload)

        assertEquals(listOf("p1", "p2"), dto.people.map { it.id })
        assertEquals("Ada", dto.people[0].name)
        assertEquals("cluster-1", dto.people[0].faceThumbId)
        assertNull(dto.people[1].name)
        assertNull(dto.people[1].faceThumbId)

        val minimal = json.decodeFromString(MediaItemWithAlbumsDto.serializer(), """{"media_item":{}}""")
        assertEquals(emptyList<MediaItemPersonRefDto>(), minimal.people)
    }
}
