package dev.ruurd.photos.core.common

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Official BLAKE3 test vectors (`test_vectors.json`): input byte `i` is `i % 251`.
 */
class Blake3HasherTest {

    private fun input(size: Int): ByteArray = ByteArray(size) { index -> (index % 251).toByte() }

    private suspend fun hash(size: Int): Blake3Digest = Blake3DigestComputer.hash(ByteArrayInputStream(input(size)))

    @Test
    fun `empty input matches the official vector`() = runTest {
        val digest = hash(0)
        assertEquals("af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262", digest.hash)
        assertEquals(0L, digest.sizeBytes)
    }

    @Test
    fun `one byte matches the official vector`() = runTest {
        val digest = hash(1)
        assertEquals("2d3adedff11b61f14c886e35afa036736dcd87a74d27b5c1510225d0f592e213", digest.hash)
        assertEquals(1L, digest.sizeBytes)
    }

    @Test
    fun `1024 bytes match the official vector`() = runTest {
        val digest = hash(1024)
        assertEquals("42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7", digest.hash)
        assertEquals(1024L, digest.sizeBytes)
    }

    @Test
    fun `102400 bytes match the official vector`() = runTest {
        val digest = hash(102_400)
        assertEquals("bc3e3d41a1146b069abffad3c0d44860cf664390afce4d9661f7902e7943e085", digest.hash)
        assertEquals(102_400L, digest.sizeBytes)
    }

    @Test
    fun `size counts bytes actually read`() = runTest {
        // Same bytes, tiny stream chunks: the digest must not depend on read boundaries.
        val expected = Blake3DigestComputer.hash(ByteArrayInputStream(input(2048)))
        val chunked = Blake3DigestComputer.hash(
            object : ByteArrayInputStream(input(2048)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 7))
            },
        )
        assertEquals(expected.hash, chunked.hash)
        assertEquals(2048L, chunked.sizeBytes)
    }
}
