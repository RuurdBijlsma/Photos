package dev.ruurd.photos.features.people

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.domain.model.Person
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import java.util.Locale

const val DEFAULT_NAME_SUGGESTION_LIMIT = 25

@Immutable
data class NameSuggestion(
    val person: Person,
    val lowercaseName: String,
)

@Immutable
data class PersonMergePair(
    val source: Person,
    val target: Person,
)

fun normalizePersonName(raw: String): String? = raw.trim().takeIf { it.isNotEmpty() }

fun isUnchangedPersonName(draft: String, currentName: String?): Boolean =
    normalizePersonName(draft).orEmpty() == currentName?.trim().orEmpty()

fun buildNameSuggestionIndex(
    people: List<Person>,
    excludePersonId: String,
): ImmutableList<NameSuggestion> = buildNameSuggestionIndex(people, setOf(excludePersonId))

fun buildNameSuggestionIndex(
    people: List<Person>,
    excludePersonIds: Set<String>,
): ImmutableList<NameSuggestion> = people
    .mapNotNull { person ->
        if (person.id in excludePersonIds) return@mapNotNull null
        val displayName = person.displayName ?: return@mapNotNull null
        NameSuggestion(person = person, lowercaseName = displayName.lowercase(Locale.ROOT))
    }
    .sortedWith(
        compareByDescending<NameSuggestion> { it.person.photoCount }
            .thenBy { it.lowercaseName }
            .thenBy { it.person.displayName.orEmpty() }
            .thenBy { it.person.id },
    )
    .toImmutableList()

fun filterNameSuggestions(
    index: List<NameSuggestion>,
    query: String,
    limit: Int = DEFAULT_NAME_SUGGESTION_LIMIT,
): ImmutableList<Person> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (limit <= 0) return kotlinx.collections.immutable.persistentListOf()
    return index.asSequence()
        .filter { normalizedQuery.isEmpty() || it.lowercaseName.contains(normalizedQuery) }
        .map { it.person }
        .take(limit)
        .toList()
        .toImmutableList()
}

fun findNameCollision(
    people: List<Person>,
    currentPersonId: String,
    name: String,
): Person? = findNameCollision(people, setOf(currentPersonId), name)

fun findNameCollision(
    people: List<Person>,
    excludePersonIds: Set<String>,
    name: String,
): Person? {
    val normalized = normalizePersonName(name)?.lowercase(Locale.ROOT) ?: return null
    return people.firstOrNull { person ->
        person.id !in excludePersonIds &&
            person.displayName?.lowercase(Locale.ROOT) == normalized
    }
}

/** Strict `>` keeps the existing person when counts tie, matching web. */
fun selectCollisionMergePair(current: Person, existing: Person): PersonMergePair =
    if (current.photoCount > existing.photoCount) {
        PersonMergePair(source = current, target = existing)
    } else {
        PersonMergePair(source = existing, target = current)
    }

fun buildMergePickerOptions(
    people: List<Person>,
    currentPersonId: String,
): ImmutableList<Person> = people
    .filter { it.id != currentPersonId }
    .sortedWith(
        compareBy<Person> { it.isUnnamed }
            .thenBy { it.displayName?.lowercase(Locale.ROOT).orEmpty() }
            .thenByDescending { it.photoCount }
            .thenBy { it.id },
    )
    .toImmutableList()

fun mergeResultName(source: Person, target: Person): String? =
    source.displayName ?: target.displayName
