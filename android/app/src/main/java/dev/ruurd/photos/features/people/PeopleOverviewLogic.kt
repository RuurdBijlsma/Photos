package dev.ruurd.photos.features.people

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.domain.model.Person
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

@Immutable
data class PeopleSection(
    val isUnnamed: Boolean,
    val people: ImmutableList<Person>,
)

@Immutable
sealed interface PeopleGridEntry {
    val key: String
    val contentType: String

    @Immutable
    data class PersonCard(val person: Person) : PeopleGridEntry {
        override val key: String = "person:${person.id}"
        override val contentType: String = "person_card"
    }

    @Immutable
    data class UnnamedHeader(val count: Int) : PeopleGridEntry {
        override val key: String = "unnamed_header"
        override val contentType: String = "unnamed_header"
    }
}

fun buildPeopleSections(people: List<Person>): ImmutableList<PeopleSection> {
    val sorted = people.sortedWith(
        compareByDescending<Person> { it.photoCount }.thenBy { it.id },
    )
    val named = sorted.filterNot { it.isUnnamed }
    val unnamed = sorted.filter { it.isUnnamed }
    return buildList {
        if (named.isNotEmpty()) add(PeopleSection(isUnnamed = false, people = named.toImmutableList()))
        if (unnamed.isNotEmpty()) add(PeopleSection(isUnnamed = true, people = unnamed.toImmutableList()))
    }.toImmutableList()
}

fun buildPeopleGridEntries(sections: List<PeopleSection>): ImmutableList<PeopleGridEntry> =
    buildList {
        for (section in sections) {
            if (section.people.isEmpty()) continue
            if (section.isUnnamed) add(PeopleGridEntry.UnnamedHeader(section.people.size))
            section.people.forEach { person -> add(PeopleGridEntry.PersonCard(person)) }
        }
    }.toImmutableList()

fun flattenPeopleSections(sections: List<PeopleSection>): ImmutableList<Person> =
    sections.flatMap { it.people }.toImmutableList()

fun peopleGridColumns(widthDp: Float): Int = when {
    widthDp < 340f -> 2
    widthDp < 600f -> 3
    widthDp < 840f -> 5
    else -> 6
}

fun personGridAvatarSizeDp(widthDp: Float, columns: Int): Float {
    val cellWidthDp = (widthDp - 32f - 10f * (columns - 1)) / columns
    return (cellWidthDp - 16f).coerceIn(84f, 112f)
}
