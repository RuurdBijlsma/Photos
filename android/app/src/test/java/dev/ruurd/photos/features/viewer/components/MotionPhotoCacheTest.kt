package dev.ruurd.photos.features.viewer.components

import dev.ruurd.photos.core.common.AppDispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

class MotionPhotoCacheTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `copies exact byte range`() {
        val source = tempFolder.newFile("source.bin").also { it.writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)) }
        val dest = File(tempFolder.root, "dest.mp4")

        assertTrue(MotionPhotoCache.copyRange(source.inputStream().buffered(), 2L, 4L, dest))
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), dest.readBytes())
    }

    @Test
    fun `fails on truncated source`() {
        val source = tempFolder.newFile("source.bin").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val dest = File(tempFolder.root, "dest.mp4")

        assertFalse(MotionPhotoCache.copyRange(source.inputStream().buffered(), 0L, 4L, dest))
        assertFalse(dest.exists())
        assertFalse(File(tempFolder.root, "dest.mp4.part").exists())
    }

    @Test
    fun `rejects negative offset or non-positive length`() {
        val source = tempFolder.newFile("source.bin").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val dest = File(tempFolder.root, "dest.mp4")

        assertFalse(MotionPhotoCache.copyRange(source.inputStream().buffered(), -1L, 2L, dest))
        assertFalse(MotionPhotoCache.copyRange(source.inputStream().buffered(), 0L, 0L, dest))
        assertFalse(dest.exists())
    }

    @Test
    fun `handles source ending exactly at length`() {
        val source = tempFolder.newFile("source.bin").also { it.writeBytes(byteArrayOf(9, 8, 7, 6)) }
        val dest = File(tempFolder.root, "dest.mp4")

        assertTrue(MotionPhotoCache.copyRange(source.inputStream().buffered(), 1L, 3L, dest))
        assertArrayEquals(byteArrayOf(8, 7, 6), dest.readBytes())
    }

    @Test
    fun `rejects overflow length`() {
        val source = tempFolder.newFile("source.bin").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val dest = File(tempFolder.root, "dest.mp4")

        assertFalse(MotionPhotoCache.copyRange(source.inputStream().buffered(), 1L, Long.MAX_VALUE, dest))
        assertFalse(dest.exists())
        assertFalse(File(tempFolder.root, "dest.mp4.part").exists())
    }

    @Test
    fun `concurrent copies of one range share a single read`() = runTest {
        val cache = cache()
        var reads = 0
        val first = async {
            cache.copyManaged("uri-x", 0L, 4L) { part ->
                reads++
                delay(50)
                part.writeBytes(byteArrayOf(1, 2, 3, 4))
                true
            }
        }
        val second = async {
            cache.copyManaged("uri-x", 0L, 4L) { part ->
                reads++
                delay(50)
                part.writeBytes(byteArrayOf(9, 9, 9, 9))
                true
            }
        }

        val firstResult = first.await()
        val secondResult = second.await()

        assertEquals(1, reads)
        assertNotNull(firstResult)
        assertSame(firstResult, secondResult)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), firstResult!!.readBytes())
    }

    @Test
    fun `trims least recently used files beyond the byte budget`() = runTest {
        val cache = cache(maxSizeBytes = 250)
        seed("old1.mp4", modified = 1_000)
        seed("old2.mp4", modified = 2_000)
        seed("old3.mp4", modified = 3_000)
        var reads = 0

        val result = cache.copyManaged("uri-new", 0L, 100L) { part ->
            reads++
            part.writeBytes(ByteArray(100))
            true
        }

        assertNotNull(result)
        assertEquals("uri-new_0_100.mp4", result!!.name)
        assertFalse(File(tempFolder.root, "old1.mp4").exists())
        assertFalse(File(tempFolder.root, "old2.mp4").exists())
        assertTrue(File(tempFolder.root, "old3.mp4").exists())
        assertEquals(1, reads)

        // A cache hit returns the file without reading the source again.
        val hit = cache.copyManaged("uri-new", 0L, 100L) { part ->
            reads++
            true
        }
        assertEquals(result, hit)
        assertEquals(1, reads)
    }

    @Test
    fun `evict removes the evicted uri files and forces a re-copy`() = runTest {
        val cache = cache()
        var reads = 0
        cache.copyManaged("content://media/images/1", 0L, 100L) { part ->
            reads++
            part.writeBytes(ByteArray(100))
            true
        }
        cache.copyManaged("content://media/images/2", 0L, 100L) { part ->
            reads++
            part.writeBytes(ByteArray(100))
            true
        }
        assertEquals(2, reads)

        cache.evict("content://media/images/1")

        assertFalse(File(tempFolder.root, cache.keyFor("content://media/images/1", 0L, 100L)).exists())
        assertTrue(File(tempFolder.root, cache.keyFor("content://media/images/2", 0L, 100L)).exists())

        cache.copyManaged("content://media/images/1", 0L, 100L) { part ->
            reads++
            part.writeBytes(ByteArray(100))
            true
        }
        assertEquals(3, reads)
    }

    @Test
    fun `evict during an in-flight copy discards the published file`() = runTest {
        val cache = cache()

        // UNDISPATCHED so the copy is in flight (suspended mid-read) when the evict lands.
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            cache.copyManaged("uri-y", 0L, 100L) { part ->
                delay(100)
                part.writeBytes(ByteArray(100))
                true
            }
        }
        cache.evict("uri-y")

        assertNull(result.await())
        assertFalse(File(tempFolder.root, cache.keyFor("uri-y", 0L, 100L)).exists())
    }

    @Test
    fun `copy started after evict does not join the cancelled in-flight read`() = runTest {
        val cache = cache()

        val staleCopy = async(start = CoroutineStart.UNDISPATCHED) {
            cache.copyManaged("uri-z", 0L, 100L) { part ->
                delay(100)
                part.writeBytes(ByteArray(100) { 1 })
                true
            }
        }
        cache.evict("uri-z")

        val freshCopy = async {
            cache.copyManaged("uri-z", 0L, 100L) { part ->
                part.writeBytes(ByteArray(100) { 2 })
                true
            }
        }

        assertNull(staleCopy.await())
        val freshFile = freshCopy.await()
        assertNotNull(freshFile)
        assertArrayEquals(ByteArray(100) { 2 }, freshFile!!.readBytes())
    }

    @Test
    fun `copyFromChannel reads only the requested byte length when trailing bytes exist`() = runTest {
        val cache = cache()
        val source = tempFolder.newFile("channel_source.bin").also {
            it.writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7))
        }
        val output = ByteArrayOutputStream()

        val ok = FileInputStream(source).channel.use { channel ->
            channel.position(2L)
            cache.copyFromChannel(channel, length = 3L, output = output)
        }

        assertTrue(ok)
        assertArrayEquals(byteArrayOf(2, 3, 4), output.toByteArray())
    }

    private fun TestScope.cache(maxSizeBytes: Long = 1024) = MotionPhotoCache(
        directory = tempFolder.root,
        scope = backgroundScope,
        dispatchers = TestDispatchers(testScheduler),
        maxSizeBytes = maxSizeBytes,
    )

    private fun seed(name: String, modified: Long) {
        File(tempFolder.root, name).apply {
            writeBytes(ByteArray(100))
            setLastModified(modified)
        }
    }

    private class TestDispatchers(scheduler: TestCoroutineScheduler) : AppDispatchers {
        override val default = UnconfinedTestDispatcher(scheduler)
        override val io = UnconfinedTestDispatcher(scheduler)
        override val main = UnconfinedTestDispatcher(scheduler)
    }
}
