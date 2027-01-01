package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.DailyCardEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyCardModelsTest {

    private fun entity(
        id: Int,
        cardType: String,
        thumbnailId: String? = "m1",
        payloadJson: String,
    ) = DailyCardEntity(
        id = id,
        cacheDate = "2026-12-30",
        serverCardDate = "2026-12-30",
        cardType = cardType,
        title = "Title $id",
        subtitle = "Sub $id",
        thumbnailMediaItemId = thumbnailId,
        payloadJson = payloadJson,
        sortOrder = DailyCardType.sortOrderFor(cardType),
        fetchedAtMs = 1L,
    )

    private fun mediaRow(
        id: String,
        cloudId: String,
        localUri: String? = null,
        hasThumbnails: Boolean = true,
        isVideo: Boolean = false,
        syncStatus: SyncStatus = SyncStatus.SYNCED,
    ) = MediaEntity(
        id = id,
        cloudId = cloudId,
        localContentUri = localUri,
        bucketId = null,
        bucketName = null,
        relativePath = null,
        autoBackupSuppressed = false,
        sizeBytes = 100L,
        ratio = 1.5f,
        sortTimestamp = 1000L,
        timezoneOffsetMinutes = 0,
        yearMonth = 202612,
        isVideo = isVideo,
        durationMs = null,
        hasThumbnails = hasThumbnails,
        blake3Hash = null,
        syncStatus = syncStatus,
    )

    @Test
    fun `hasThumbnails prefers embedded payload, then Room fallback, then false`() {
        val card = entity(
            id = 1,
            cardType = "on_this_day",
            thumbnailId = "m1",
            payloadJson = """{"mediaItems":[{"id":"m1","hasThumbnails":true,"isVideo":false}]}""",
        )
        val resolved = filterDailyCard(card, emptySet())!!
        val summaryEmbedded = resolved.toSummary(
            preferredMediaRowsByCloudId(listOf(mediaRow("r1", "m1", localUri = "content://1", hasThumbnails = false))),
        )
        assertTrue(summaryEmbedded.thumbnailHasThumbnails)
        assertEquals("content://1", summaryEmbedded.thumbnailLocalContentUri)

        // Cover not in payload -> uses Room fallback
        val externalCoverCard = entity(
            id = 2,
            cardType = "cluster",
            thumbnailId = "ext",
            payloadJson = """{"mediaItems":[{"id":"m2","hasThumbnails":false}]}""",
        )
        val resolvedExt = filterDailyCard(externalCoverCard, emptySet())!!
        val summaryRoom = resolvedExt.toSummary(
            preferredMediaRowsByCloudId(listOf(mediaRow("r2", "ext", hasThumbnails = true))),
        )
        assertTrue(summaryRoom.thumbnailHasThumbnails)

        val summaryUnknown = resolvedExt.toSummary(emptyMap())
        assertFalse(summaryUnknown.thumbnailHasThumbnails)
    }

    @Test
    fun `binned cover falls back to first surviving item and empty card is dropped`() {
        val card = entity(
            id = 1,
            cardType = "on_this_day",
            thumbnailId = "m1",
            payloadJson = """{"mediaItems":[{"id":"m1","hasThumbnails":true},{"id":"m2","hasThumbnails":false}]}""",
        )
        val resolved = filterDailyCard(card, excludedIds = setOf("m1"))!!
        assertEquals("m2", resolved.effectiveThumbnailId)
        assertEquals(listOf("m2"), resolved.survivingItems.map { it.id })

        val dropped = filterDailyCard(card, excludedIds = setOf("m1", "m2"))
        assertNull(dropped)
    }

    @Test
    fun `display ordering matches backend sort order`() {
        val unsorted = listOf(
            DailyCardSummary(4, DailyCardType.ESTIMATR, "E", null, null, false, null, false, 1),
            DailyCardSummary(3, DailyCardType.PERSON_THROUGH_THE_YEARS, "P", null, null, false, null, false, 1),
            DailyCardSummary(2, DailyCardType.CLUSTER, "C", null, null, false, null, false, 1),
            DailyCardSummary(1, DailyCardType.ON_THIS_DAY, "O", null, null, false, null, false, 1),
        )
        assertEquals(
            listOf(
                DailyCardType.ON_THIS_DAY,
                DailyCardType.CLUSTER,
                DailyCardType.PERSON_THROUGH_THE_YEARS,
                DailyCardType.ESTIMATR,
            ),
            sortDailyCardSummaries(unsorted).map { it.cardType },
        )
    }

    @Test
    fun `toRemoteMediaSeed clamps durationMs and parses takenAtLocal`() {
        val item = DailyCardMediaItem(
            id = "m1",
            ratio = 1.5f,
            durationMs = 5_000_000_000L, // exceeds Int range; a video longer than ~24 days
            hasThumbnails = true,
            isVideo = true,
            width = 100,
            height = 200,
            usePanoramaViewer = false,
            takenAtLocal = "2026-12-30T10:15:30",
        )
        val seed = item.toRemoteMediaSeed()
        assertEquals("m1", seed.cloudId)
        assertEquals(Int.MAX_VALUE, seed.durationMs)
        assertTrue(seed.sortTimestamp > 0L)

        val clamped = item.copy(durationMs = -5L, takenAtLocal = null)
        val negativeSeed = clamped.toRemoteMediaSeed()
        assertEquals(0, negativeSeed.durationMs)
        assertEquals(0L, negativeSeed.sortTimestamp)

        assertNull(item.copy(durationMs = null).toRemoteMediaSeed().durationMs)
    }

    @Test
    fun `preferredMediaRowsByCloudId prefers row with localContentUri`() {
        val rows = listOf(
            mediaRow("cloud_m1", "m1", localUri = null, syncStatus = SyncStatus.CLOUD_ONLY),
            mediaRow("local_m1", "m1", localUri = "content://media/1", syncStatus = SyncStatus.SYNCED),
        )
        val picked = preferredMediaRowsByCloudId(rows)["m1"]
        assertEquals("content://media/1", picked?.localContentUri)
    }
}
