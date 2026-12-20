package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemStatsDtoTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = true
    }

    @Test
    fun `parses server camelCase stats while ignoring unknown fields`() {
        val decoded = json.decodeFromString<SystemStatsDto>(
            """
            {
              "isIngesting": true,
              "hasClusteredPeople": false,
              "hasClusteredPhotos": true,
              "allowFileModifications": false,
              "allowFileDeletion": true,
              "disk": {
                "appDataDrive": {"diskAvailable": 10, "diskUsed": 20, "diskTotal": 30},
                "mediaDrive": {"diskAvailable": 1, "diskUsed": 2, "diskTotal": 3},
                "areSameDrive": true
              },
              "mediaFolderAvailable": true,
              "mediaFolderError": null
            }
            """.trimIndent(),
        )

        assertEquals(
            SystemStatsDto(
                allowFileDeletion = true,
                allowFileModifications = false,
                isIngesting = true,
                mediaFolderAvailable = true,
            ),
            decoded,
        )
    }

    @Test
    fun `missing or unknown boolean fields default to conservative false`() {
        val decoded = json.decodeFromString<SystemStatsDto>("""{"futureFlag":true}""")

        assertFalse(decoded.allowFileDeletion)
        assertFalse(decoded.allowFileModifications)
        assertFalse(decoded.isIngesting)
        assertFalse(decoded.mediaFolderAvailable)
        assertTrue(decoded == SystemStatsDto())
    }
}
