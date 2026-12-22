package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.proto.PersonInfo
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonTest {

    @Test
    fun `displayName trims and treats blank as unnamed`() {
        val named = Person(
            id = "p1",
            name = "  Ada  ",
            photoCount = 4,
            faceThumbId = "c2",
            faceClusterIds = persistentListOf("c1", "c2"),
        )
        assertEquals("Ada", named.displayName)
        assertFalse(named.isUnnamed)
        assertEquals("c2", named.mainClusterId)

        val blank = named.copy(name = "   ")
        assertNull(blank.displayName)
        assertTrue(blank.isUnnamed)
        assertEquals("c2", blank.mainClusterId)
    }

    @Test
    fun `mainClusterId falls back to the first cluster and then null`() {
        val fallback = Person(
            id = "p1",
            name = null,
            photoCount = 0,
            faceThumbId = null,
            faceClusterIds = persistentListOf("c1", "c2"),
        )
        assertEquals("c1", fallback.mainClusterId)

        val empty = fallback.copy(faceClusterIds = persistentListOf())
        assertNull(empty.mainClusterId)
    }

    @Test
    fun `PersonInfo maps optional fields and blank covers to null`() {
        val info = PersonInfo.newBuilder()
            .setId("p1")
            .setName(" ")
            .setPhotoCount(3)
            .setFaceThumbId(" ")
            .addAllFaceClusterIds(listOf("c1", "c2"))
            .build()

        val person = info.toDomain()

        assertEquals("p1", person.id)
        assertNull(person.name)
        assertEquals(3, person.photoCount)
        assertNull(person.faceThumbId)
        assertEquals(listOf("c1", "c2"), person.faceClusterIds)
    }

    @Test
    fun `PersonInfo without optional fields maps cleanly`() {
        val person = PersonInfo.newBuilder().setId("p2").build().toDomain()

        assertEquals("p2", person.id)
        assertNull(person.name)
        assertNull(person.faceThumbId)
        assertTrue(person.faceClusterIds.isEmpty())
    }
}
