package dev.ruurd.photos.features.viewer.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
}
