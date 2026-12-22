package dev.ruurd.photos.core.image

import dev.ruurd.photos.features.people.photoCountText
import org.junit.Assert.assertEquals
import org.junit.Test

class PersonImageRequestsTest {

    @Test
    fun `avatarUrl prefers the direct face cluster webp when a cluster id exists`() {
        assertEquals(
            "http://example.test/hosted/face-clusters/cluster-1.webp",
            PersonImageRequests.avatarUrl(
                baseUrl = "http://example.test",
                personId = "person-1",
                clusterId = "cluster-1",
            ),
        )
    }

    @Test
    fun `avatarUrl falls back to the person thumbnail endpoint when no cluster id exists`() {
        assertEquals(
            "http://example.test/api/people/person-1/thumbnail",
            PersonImageRequests.avatarUrl(
                baseUrl = "http://example.test",
                personId = "person-1",
                clusterId = null,
            ),
        )
        assertEquals(
            "http://example.test/api/people/person-1/thumbnail",
            PersonImageRequests.avatarUrl(
                baseUrl = "http://example.test",
                personId = "person-1",
                clusterId = "   ",
            ),
        )
    }

    @Test
    fun `avatar size tiers use the shared 256 and 384 pixel buckets`() {
        assertEquals(256, PersonAvatarSize.Compact.pixels)
        assertEquals(384, PersonAvatarSize.Detail.pixels)
        assertEquals(PersonAvatarSize.Compact, PersonAvatarSize.forAvatarDp(80f))
        assertEquals(PersonAvatarSize.Detail, PersonAvatarSize.forAvatarDp(104f))
        assertEquals(PersonAvatarSize.Detail, PersonAvatarSize.forAvatarDp(128f))
    }

    @Test
    fun `photoCountText is singular aware`() {
        assertEquals("1 photo", photoCountText(1))
        assertEquals("2 photos", photoCountText(2))
    }
}
