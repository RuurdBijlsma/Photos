package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/**
 * Partial update for `PATCH /api/people/{id}`. The server renames this request to camelCase and
 * applies the same `UpdateField<T>` rules as `UpdateMediaItemRequestDto`: untouched fields are
 * omitted (`PatchField.Ignore`), explicit `SetNull` clears the column, `Value` sets it.
 */
@Serializable
data class UpdatePersonRequestDto(
    val name: PatchField<String> = PatchField.Ignore,
    val faceThumbId: PatchField<String> = PatchField.Ignore,
)

/** `POST /api/people/{id}/merge`; path `{id}` survives, [targetPersonId] is deleted. */
@Serializable
data class MergePersonRequestDto(
    val targetPersonId: String,
)
