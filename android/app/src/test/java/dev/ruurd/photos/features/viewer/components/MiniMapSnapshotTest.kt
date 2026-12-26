package dev.ruurd.photos.features.viewer.components

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import sun.misc.Unsafe

class MiniMapSnapshotTest {
    @Test
    fun keyRoundsCoordinatesToThreeDecimals() {
        val a = miniMapSnapshotKey(
            latitude = 52.36761,
            longitude = 4.90412,
            isDark = false,
            widthPx = 900,
            heightPx = 500,
        )
        val b = miniMapSnapshotKey(
            latitude = 52.36795,
            longitude = 4.90449,
            isDark = false,
            widthPx = 900,
            heightPx = 500,
        )
        val c = miniMapSnapshotKey(
            latitude = 52.3686,
            longitude = 4.90412,
            isDark = false,
            widthPx = 900,
            heightPx = 500,
        )

        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun keySeparatesDarkAndLightThemes() {
        val light = miniMapSnapshotKey(52.3676, 4.9041, isDark = false, widthPx = 900, heightPx = 500)
        val dark = miniMapSnapshotKey(52.3676, 4.9041, isDark = true, widthPx = 900, heightPx = 500)

        assertNotEquals(light, dark)
    }

    @Test
    fun keyBucketsNearbySizesAndClampsMinimum() {
        val base = miniMapSnapshotKey(52.3676, 4.9041, isDark = false, widthPx = 900, heightPx = 500)
        val nearby = miniMapSnapshotKey(52.3676, 4.9041, isDark = false, widthPx = 910, heightPx = 510)
        val tiny = miniMapSnapshotKey(52.3676, 4.9041, isDark = false, widthPx = 1, heightPx = 1)

        assertEquals(base, nearby)
        assertEquals(64, tiny.widthPx)
        assertEquals(64, tiny.heightPx)
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedByEntryCount() {
        val cache = MiniMapSnapshotCache(maxEntries = 2, maxBytes = 10_000)
        val k1 = miniMapSnapshotKey(1.0, 1.0, isDark = false, widthPx = 128, heightPx = 128)
        val k2 = miniMapSnapshotKey(2.0, 2.0, isDark = false, widthPx = 128, heightPx = 128)
        val k3 = miniMapSnapshotKey(3.0, 3.0, isDark = false, widthPx = 128, heightPx = 128)

        cache.put(k1, stubBitmap(), byteCount = 100)
        cache.put(k2, stubBitmap(), byteCount = 100)
        assertNotNull(cache.get(k1)) // Touch k1 so k2 is LRU.
        cache.put(k3, stubBitmap(), byteCount = 100)

        assertEquals(2, cache.size())
        assertNotNull(cache.get(k1))
        assertNull(cache.get(k2))
        assertNotNull(cache.get(k3))
    }

    @Test
    fun cacheEvictsByByteBudgetAndSkipsOversizedEntry() {
        val cache = MiniMapSnapshotCache(maxEntries = 6, maxBytes = 250)
        val k1 = miniMapSnapshotKey(1.0, 1.0, isDark = false, widthPx = 128, heightPx = 128)
        val k2 = miniMapSnapshotKey(2.0, 2.0, isDark = false, widthPx = 128, heightPx = 128)
        val kBig = miniMapSnapshotKey(3.0, 3.0, isDark = false, widthPx = 128, heightPx = 128)

        cache.put(k1, stubBitmap(), byteCount = 150)
        cache.put(k2, stubBitmap(), byteCount = 150)

        assertNull(cache.get(k1))
        assertNotNull(cache.get(k2))

        cache.put(kBig, stubBitmap(), byteCount = 300)
        assertNull(cache.get(kBig))
        assertNotNull(cache.get(k2))
    }

    private fun stubBitmap(): Bitmap {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as Unsafe
        return unsafe.allocateInstance(Bitmap::class.java) as Bitmap
    }
}
