package dev.ruurd.photos.features.people

import dev.ruurd.photos.domain.model.Person
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleOverviewLogicTest {

    @Test
    fun `sections partition named first then unnamed sorted by count descending and id`() {
        val people = listOf(
            person(id = "b", name = "Bob", count = 3),
            person(id = "u2", name = null, count = 5),
            person(id = "a", name = "Alice", count = 3),
            person(id = "u1", name = "   ", count = 9),
            person(id = "c", name = "Cara", count = 8),
        )

        val sections = buildPeopleSections(people)

        assertEquals(2, sections.size)
        assertEquals(false, sections[0].isUnnamed)
        assertEquals(listOf("c", "a", "b"), sections[0].people.map { it.id })
        assertEquals(true, sections[1].isUnnamed)
        assertEquals(listOf("u1", "u2"), sections[1].people.map { it.id })
    }

    @Test
    fun `empty sections and headers are omitted`() {
        val onlyNamed = buildPeopleSections(listOf(person("a", "Alice", 2)))
        assertEquals(1, onlyNamed.size)
        assertEquals(false, onlyNamed.single().isUnnamed)

        val onlyUnnamed = buildPeopleSections(listOf(person("u", null, 2)))
        assertEquals(1, onlyUnnamed.size)
        assertEquals(listOf(PeopleGridEntry.UnnamedHeader(1), PeopleGridEntry.PersonCard(onlyUnnamed.single().people.single())), buildPeopleGridEntries(onlyUnnamed))

        assertTrue(buildPeopleSections(emptyList()).isEmpty())
        assertTrue(buildPeopleGridEntries(emptyList()).isEmpty())
    }

    @Test
    fun `grid entries place the full-span unnamed header before unnamed cards`() {
        val sections = buildPeopleSections(
            listOf(
                person("a", "Alice", 4),
                person("u", null, 2),
            ),
        )

        val entries = buildPeopleGridEntries(sections)

        assertEquals(
            listOf("person_card", "unnamed_header", "person_card"),
            entries.map { it.contentType },
        )
        assertEquals("person:a", entries[0].key)
        assertEquals(PeopleGridEntry.UnnamedHeader(1), entries[1])
        assertEquals("person:u", entries[2].key)
    }

    @Test
    fun `columns use the spec width breakpoints including 448dp to 3 columns`() {
        assertEquals(2, peopleGridColumns(339f))
        assertEquals(2, peopleGridColumns(340f - 0.1f))
        assertEquals(3, peopleGridColumns(340f))
        assertEquals(3, peopleGridColumns(448f))
        assertEquals(3, peopleGridColumns(599f))
        assertEquals(5, peopleGridColumns(600f))
        assertEquals(5, peopleGridColumns(839f))
        assertEquals(6, peopleGridColumns(840f))
        assertEquals(6, peopleGridColumns(1200f))
    }

    @Test
    fun `carousel order keeps named people ahead of unnamed people`() {
        val sections = buildPeopleSections(
            listOf(
                person("u1", null, 50),
                person("b", "Bob", 2),
                person("u2", "  ", 20),
                person("a", "Alice", 5),
            ),
        )

        val ordered = flattenPeopleSections(sections)

        assertEquals(listOf("a", "b", "u1", "u2"), ordered.map { it.id })
    }

    @Test
    fun `avatar size scales with cell width and clamps to readable bounds`() {
        assertEquals(84f, personGridAvatarSizeDp(widthDp = 340f, columns = 3), 0.1f)
        assertEquals(86.7f, personGridAvatarSizeDp(widthDp = 360f, columns = 3), 0.1f)
        assertEquals(104f, personGridAvatarSizeDp(widthDp = 412f, columns = 3), 0.1f)
        assertEquals(112f, personGridAvatarSizeDp(widthDp = 448f, columns = 3), 0.1f)
        assertEquals(112f, personGridAvatarSizeDp(widthDp = 1200f, columns = 6), 0.1f)
    }

    private fun person(id: String, name: String?, count: Int): Person = Person(
        id = id,
        name = name,
        photoCount = count,
        faceThumbId = null,
        faceClusterIds = persistentListOf(),
    )
}
