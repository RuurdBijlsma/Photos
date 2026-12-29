package dev.ruurd.photos.features.map.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MapMarkerBitmapsTest {

    @Test
    fun resolveMarkerShape_distinguishesClusterPhotoAndVideo() {
        assertEquals(MapMarkerShape.CLUSTER_CIRCLE, resolveMarkerShape(isCluster = true, isVideo = false))
        assertEquals(MapMarkerShape.CLUSTER_CIRCLE, resolveMarkerShape(isCluster = true, isVideo = true))
        assertEquals(MapMarkerShape.PHOTO_ROUNDED, resolveMarkerShape(isCluster = false, isVideo = false))
        assertEquals(MapMarkerShape.VIDEO_ROUNDED, resolveMarkerShape(isCluster = false, isVideo = true))
    }

    @Test
    fun markerImageId_includesShapeAndCloudId() {
        val clusterId = markerImageId(MapMarkerShape.CLUSTER_CIRCLE, "abc-123")
        val photoId = markerImageId(MapMarkerShape.PHOTO_ROUNDED, "abc-123")
        val videoId = markerImageId(MapMarkerShape.VIDEO_ROUNDED, "abc-123")

        assertEquals("c_abc-123", clusterId)
        assertEquals("p_abc-123", photoId)
        assertEquals("v_abc-123", videoId)
        assertNotEquals(clusterId, photoId)
        assertNotEquals(photoId, videoId)
    }

    @Test
    fun formatClusterCount_keepsExactBelowThousandAndAbbreviatesAbove() {
        assertEquals("2", formatClusterCount(2))
        assertEquals("42", formatClusterCount(42))
        assertEquals("999", formatClusterCount(999))
        assertEquals("1.0k", formatClusterCount(1_000))
        assertEquals("1.2k", formatClusterCount(1_240))
        assertEquals("9.9k", formatClusterCount(9_900))
        assertEquals("10k", formatClusterCount(10_000))
        assertEquals("42k", formatClusterCount(42_500))
    }

    @Test
    fun clusterExpandThreshold_andFetchHeightMatchSpec() {
        assertEquals(500, MapMarkerController.MAX_CLUSTER_LEAVES_FOR_BOUNDS)
        assertEquals(144, MapMarkerController.MARKER_FETCH_HEIGHT_PX)
    }
}
