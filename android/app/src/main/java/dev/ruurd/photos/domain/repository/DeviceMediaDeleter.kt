package dev.ruurd.photos.domain.repository

/**
 * `MediaStore.createDeleteRequest` behind an interface so the deletion use cases stay pure JVM
 * testable (the real implementation needs an `Activity` result callback).
 */
interface DeviceMediaDeleter {

    /**
     * Asks the OS for permission to delete [contentUris], in chunks, invoking [onChunkConfirmed]
     * with each chunk's URIs as soon as that chunk is approved so Room can commit incrementally.
     * Stops at the first denied chunk. Returns every confirmed URI, including ones that were
     * already gone from disk.
     */
    suspend fun requestDelete(
        contentUris: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit = {},
    ): List<String>
}
