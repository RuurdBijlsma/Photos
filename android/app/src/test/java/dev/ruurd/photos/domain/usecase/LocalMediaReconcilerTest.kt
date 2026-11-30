package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.data.datasource.local.LocalMediaMapper
import dev.ruurd.photos.domain.model.LocalMediaFile
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.testing.FakeMediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class LocalMediaReconcilerTest {

    private val zone = ZoneId.of("UTC")

    private fun file(
        sizeBytes: Long = 1_000L,
        width: Int = 4000,
        height: Int = 2000,
        dateTakenMs: Long = 1_730_000_000_000L,
        bucketName: String = "Camera",
    ) = LocalMediaFile(
        mediaStoreId = 7,
        contentUri = "content://media/external/media/7",
        bucketId = "camera",
        bucketName = bucketName,
        relativePath = "DCIM/Camera/",
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        orientation = 0,
        dateTakenMs = dateTakenMs,
        mimeType = "image/jpeg",
        isVideo = false,
        durationMs = null,
    )

    private fun repoWith(existingFile: LocalMediaFile, hash: String? = "old-hash", cloudId: String? = null) = FakeMediaRepository().apply {
        val row = LocalMediaMapper.toEntity(existingFile, isVisibleInTimeline = true, zone = zone)
        items[row.id] = row.copy(cloudId = cloudId, blake3Hash = hash)
    }

    private suspend fun reconcile(repo: FakeMediaRepository, file: LocalMediaFile) {
        LocalMediaReconciler(repo, FakeDeviceFolderRepository()).applyFiles(
            files = listOf(file),
            knownByUri = mapOf(file.contentUri to repo.items.values.single()),
            zone = zone,
            removed = 0,
        )
    }

    @Test
    fun `a changed file size drops the stale digest`() = runTest {
        val original = file(sizeBytes = 1_000L)
        val repo = repoWith(original)

        reconcile(repo, original.copy(sizeBytes = 2_000L))

        assertNull(repo.items.values.single().blake3Hash)
    }

    @Test
    fun `a changed capture timestamp drops the stale digest`() = runTest {
        val original = file(dateTakenMs = 1_730_000_000_000L)
        val repo = repoWith(original)

        reconcile(repo, original.copy(dateTakenMs = 1_740_000_000_000L))

        assertNull(repo.items.values.single().blake3Hash)
    }

    @Test
    fun `a changed aspect ratio drops the stale digest`() = runTest {
        val original = file(width = 4000, height = 2000)
        val repo = repoWith(original)

        reconcile(repo, original.copy(width = 2000, height = 4000))

        assertNull(repo.items.values.single().blake3Hash)
    }

    @Test
    fun `an unchanged file keeps its digest`() = runTest {
        val original = file()
        val repo = repoWith(original, hash = "same-hash")

        // Same bytes; only the folder display name differs, so the row is still rewritten.
        reconcile(repo, original.copy(bucketName = "Camera Renamed"))

        assertEquals("same-hash", repo.items.values.single().blake3Hash)
    }

    @Test
    fun `a cloud-linked row keeps the server digest`() = runTest {
        val original = file(sizeBytes = 1_000L)
        val repo = repoWith(original, hash = "server-hash", cloudId = "c1")

        // The local scan only refreshes folder details for a linked row, even if the file changed.
        reconcile(repo, original.copy(sizeBytes = 2_000L, bucketName = "Camera Renamed"))

        assertEquals("server-hash", repo.items.values.single().blake3Hash)
    }
}

private class FakeDeviceFolderRepository : DeviceFolderRepository {
    private val folders = mutableListOf(
        DeviceFolderEntity(
            bucketId = "camera",
            displayName = "Camera",
            relativePath = "DCIM/Camera/",
            showInTimeline = true,
        ),
    )

    override fun observeAllFolders(): Flow<List<DeviceFolderEntity>> = emptyFlow()
    override fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>> = emptyFlow()
    override suspend fun getFolder(bucketId: String): DeviceFolderEntity? = folders.firstOrNull { it.bucketId == bucketId }

    override suspend fun upsertAll(folders: List<DeviceFolderEntity>) {
        this.folders += folders
    }

    override suspend fun setBackupEnabled(bucketId: String, enabled: Boolean) = Unit
    override suspend fun setShowInTimeline(bucketId: String, show: Boolean) = Unit
}
