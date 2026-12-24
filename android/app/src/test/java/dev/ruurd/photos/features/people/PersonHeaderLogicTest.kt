package dev.ruurd.photos.features.people

import dev.ruurd.photos.domain.model.Person
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonHeaderLogicTest {

    @Test
    fun `unnamed name tap opens rename but named does not`() {
        val unnamed = person(name = null)
        val named = person(name = "Ada")

        assertTrue(personNameTapOpensRename(unnamed))
        assertFalse(personNameTapOpensRename(named))
    }

    @Test
    fun `pencil description uses set name for unnamed and edit name for named`() {
        assertEquals("Set name", personEditNameDescription(person(name = null)))
        assertEquals("Edit name", personEditNameDescription(person(name = "Ada")))
    }

    @Test
    fun `current cover uses face thumb or falls back to first cluster`() {
        assertEquals(
            "c2",
            currentCoverClusterId(person(faceThumbId = "c2", clusters = listOf("c1", "c2"))),
        )
        assertEquals(
            "c1",
            currentCoverClusterId(person(faceThumbId = null, clusters = listOf("c1", "c2"))),
        )
        assertEquals(
            "c1",
            currentCoverClusterId(person(faceThumbId = "  ", clusters = listOf("c1"))),
        )
        assertNull(currentCoverClusterId(person(faceThumbId = null, clusters = emptyList())))
    }

    @Test
    fun `subcluster strip and separate action require more than one cluster`() {
        assertFalse(showPersonSubclusters(person(clusters = emptyList())))
        assertFalse(showPersonSubclusters(person(clusters = listOf("c1"))))
        assertTrue(showPersonSubclusters(person(clusters = listOf("c1", "c2"))))
    }

    @Test
    fun `cluster content descriptions distinguish current and selectable`() {
        assertEquals("Current main photo", clusterAvatarContentDescription(isCurrent = true))
        assertEquals("Use as main photo", clusterAvatarContentDescription(isCurrent = false))
    }

    @Test
    fun `photo count copy is plural aware and separate dialog copy matches spec`() {
        assertEquals("0 photos", photoCountText(0))
        assertEquals("1 photo", photoCountText(1))
        assertEquals("2 photos", photoCountText(2))
        assertEquals("Separate merged people?", SEPARATE_DIALOG_TITLE)
        assertEquals("This will split this person into separate groups.", SEPARATE_DIALOG_BODY)
    }

    private fun person(
        id: String = "p1",
        name: String? = "Ada",
        photoCount: Int = 2,
        faceThumbId: String? = null,
        clusters: List<String> = listOf("c1"),
    ): Person = Person(
        id = id,
        name = name,
        photoCount = photoCount,
        faceThumbId = faceThumbId,
        faceClusterIds = clusters.toImmutableList(),
    )
}
