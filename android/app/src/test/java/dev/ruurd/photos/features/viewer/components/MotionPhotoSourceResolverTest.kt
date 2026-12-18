package dev.ruurd.photos.features.viewer.components

import dev.ruurd.photos.domain.model.MediaDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoSourceResolverTest {

    private val video = LocalMotionVideo(startOffset = 100L, length = 50L, targetMs = 999L)

    @Test
    fun `local range wins over cloud when both available`() {
        val details = MediaDetails(cloudId = "c1", isMotionPhoto = true)

        val source = MotionPhotoSourceResolver.resolve(
            details = details,
            localContentUri = "content://media/1",
            localMotionVideo = video,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
        )

        assertEquals(MotionPhotoSource.LocalRange("content://media/1", 100L, 50L, 999L), source)
    }

    @Test
    fun `local range plays without details`() {
        val source = MotionPhotoSourceResolver.resolve(
            details = null,
            localContentUri = "content://media/1",
            localMotionVideo = video,
            cloudId = null,
            baseUrl = "http://server",
            isOnline = false,
            timelineHasThumbnails = false,
        )

        assertEquals(MotionPhotoSource.LocalRange("content://media/1", 100L, 50L, 999L), source)
    }

    @Test
    fun `details presentation timestamp preferred over xmp timestamp`() {
        val details = MediaDetails(
            cloudId = "c1",
            isMotionPhoto = true,
            motionPhotoPresentationTimestampUs = 3_000_000L,
        )

        val source = MotionPhotoSourceResolver.resolve(
            details = details,
            localContentUri = "content://media/1",
            localMotionVideo = video,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
        )

        assertEquals(3_000L, (source as MotionPhotoSource.LocalRange).targetMs)
    }

    @Test
    fun `zero or negative details timestamp falls back to xmp timestamp`() {
        for (us in listOf(0L, -5L)) {
            val details = MediaDetails(
                cloudId = "c1",
                isMotionPhoto = true,
                motionPhotoPresentationTimestampUs = us,
            )

            val source = MotionPhotoSourceResolver.resolve(
                details = details,
                localContentUri = "content://media/1",
                localMotionVideo = video,
                cloudId = "c1",
                baseUrl = "http://server",
                isOnline = true,
                timelineHasThumbnails = true,
            )

            assertEquals(999L, (source as MotionPhotoSource.LocalRange).targetMs)
        }
    }

    @Test
    fun `cloud source only when isMotionPhoto and timelineHasThumbnails`() {
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = MediaDetails(cloudId = "c1", isMotionPhoto = false),
                localContentUri = null,
                localMotionVideo = null,
                cloudId = "c1",
                baseUrl = "http://server",
                isOnline = true,
                timelineHasThumbnails = true,
            ),
        )
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = MediaDetails(cloudId = "c1", isMotionPhoto = true),
                localContentUri = null,
                localMotionVideo = null,
                cloudId = "c1",
                baseUrl = "http://server",
                isOnline = true,
                timelineHasThumbnails = false,
            ),
        )
        val cloud = MotionPhotoSourceResolver.resolve(
            details = MediaDetails(cloudId = "c1", isMotionPhoto = true),
            localContentUri = null,
            localMotionVideo = null,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
        )
        assertEquals("http://server/thumbnails/c1/motion.mp4", (cloud as MotionPhotoSource.Cloud).url)
    }

    @Test
    fun `cloud source requires online and non-blank cloudId`() {
        val details = MediaDetails(cloudId = "c1", isMotionPhoto = true)

        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = details,
                localContentUri = null,
                localMotionVideo = null,
                cloudId = "c1",
                baseUrl = "http://server",
                isOnline = false,
                timelineHasThumbnails = true,
            ),
        )
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = details,
                localContentUri = null,
                localMotionVideo = null,
                cloudId = " ",
                baseUrl = "http://server",
                isOnline = true,
                timelineHasThumbnails = true,
            ),
        )
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = details,
                localContentUri = null,
                localMotionVideo = null,
                cloudId = "c1",
                baseUrl = " ",
                isOnline = true,
                timelineHasThumbnails = true,
            ),
        )
    }

    @Test
    fun `null when nothing is playable`() {
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = null,
                localContentUri = null,
                localMotionVideo = null,
                cloudId = null,
                baseUrl = "http://server",
                isOnline = false,
                timelineHasThumbnails = false,
            ),
        )
    }

    @Test
    fun `timeline motion flag resolves cloud source before details arrive`() {
        val source = MotionPhotoSourceResolver.resolve(
            details = null,
            localContentUri = null,
            localMotionVideo = null,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
            timelineIsMotionPhoto = true,
            timelinePresentationTimestampUs = 1_500_000L,
        )

        assertEquals(
            MotionPhotoSource.Cloud(url = "http://server/thumbnails/c1/motion.mp4", targetMs = 1_500L),
            source,
        )
    }

    @Test
    fun `timeline timestamp fills in when details carry no timestamp`() {
        val source = MotionPhotoSourceResolver.resolve(
            details = MediaDetails(cloudId = "c1", isMotionPhoto = true),
            localContentUri = null,
            localMotionVideo = null,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
            timelineIsMotionPhoto = true,
            timelinePresentationTimestampUs = 2_000_000L,
        )

        assertEquals(2_000L, (source as MotionPhotoSource.Cloud).targetMs)
    }

    @Test
    fun `details false overrides timeline motion flag`() {
        assertNull(
            MotionPhotoSourceResolver.resolve(
                details = MediaDetails(cloudId = "c1", isMotionPhoto = false),
                localContentUri = null,
                localMotionVideo = null,
                cloudId = "c1",
                baseUrl = "http://server",
                isOnline = true,
                timelineHasThumbnails = true,
                timelineIsMotionPhoto = true,
                timelinePresentationTimestampUs = 2_000_000L,
            ),
        )
    }

    @Test
    fun `non-positive timeline timestamp is ignored`() {
        val source = MotionPhotoSourceResolver.resolve(
            details = null,
            localContentUri = null,
            localMotionVideo = null,
            cloudId = "c1",
            baseUrl = "http://server",
            isOnline = true,
            timelineHasThumbnails = true,
            timelineIsMotionPhoto = true,
            timelinePresentationTimestampUs = 0L,
        )

        assertEquals(
            MotionPhotoSource.Cloud(url = "http://server/thumbnails/c1/motion.mp4", targetMs = null),
            source,
        )
    }
}
