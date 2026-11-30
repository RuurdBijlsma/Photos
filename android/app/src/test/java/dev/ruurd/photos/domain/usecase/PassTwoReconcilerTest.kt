package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.testing.FakeMediaRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassTwoReconcilerTest {

    private class FakeCoordinator : MediaRefreshCoordinator {
        val redirected = mutableListOf<Pair<String, String>>()
        val unredirected = mutableListOf<Pair<String, String>>()

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) = Unit

        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
            redirected += oldMediaId to newMediaId
        }

        override fun unredirect(oldMediaId: String, newMediaId: String) {
            unredirected += oldMediaId to newMediaId
        }
    }

    private val repo = FakeMediaRepository()
    private val coordinator = FakeCoordinator()
    private val reconciler = PassTwoReconciler(repo, coordinator)

    private fun localRow(
        id: String = "local_1",
        uri: String = "content://media/external/images/media/1",
        status: SyncStatus = SyncStatus.LOCAL_ONLY,
    ) = MediaEntity(
        id = id,
        localContentUri = uri,
        bucketId = "camera",
        bucketName = "Camera",
        relativePath = "DCIM/Camera/",
        sizeBytes = 1024L,
        ratio = 1.5f,
        sortTimestamp = 1_730_000_000_000L,
        yearMonth = 202410,
        isVisibleInTimeline = true,
        syncStatus = status,
    )

    private fun cloudRow(cloudId: String = "a1B2c3D4e5", id: String = "cloud_$cloudId") = MediaEntity(
        id = id,
        cloudId = cloudId,
        sizeBytes = 1024L,
        ratio = 1.5f,
        sortTimestamp = 1_730_000_000_000L,
        yearMonth = 202410,
        isVisibleInTimeline = true,
        syncStatus = SyncStatus.CLOUD_ONLY,
    )

    @Test
    fun `merges into an unlinked cloud-only row and redirects the viewer`() = runTest {
        repo.upsert(localRow())
        repo.upsert(cloudRow())

        val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123")

        assertEquals("a1B2c3D4e5", linked)
        assertNull(repo.getById("local_1"))

        val merged = repo.getById("cloud_a1B2c3D4e5")!!
        assertEquals(SyncStatus.SYNCED, merged.syncStatus)
        assertEquals("content://media/external/images/media/1", merged.localContentUri)
        assertEquals("camera", merged.bucketId)
        assertEquals("hash123", merged.blake3Hash)
        assertTrue(merged.isVisibleInTimeline)
        assertEquals(1, repo.items.size)
        assertEquals(listOf("local_1" to "cloud_a1B2c3D4e5"), coordinator.redirected)
        assertTrue(coordinator.unredirected.isEmpty())
    }

    @Test
    fun `links the local row when no cloud-only row exists yet`() = runTest {
        repo.upsert(localRow())

        val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5", "other"), "hash123")

        assertEquals("a1B2c3D4e5", linked)
        val row = repo.getById("local_1")!!
        assertEquals(SyncStatus.SYNCED, row.syncStatus)
        assertEquals("a1B2c3D4e5", row.cloudId)
        assertEquals("hash123", row.blake3Hash)
        assertTrue(row.isVisibleInTimeline)
        assertTrue(coordinator.redirected.isEmpty())
    }

    @Test
    fun `a second copy of an already visible item stays hidden`() = runTest {
        repo.upsert(
            MediaEntity(
                id = "cloud_a1B2c3D4e5",
                cloudId = "a1B2c3D4e5",
                localContentUri = "other/uri",
                isVisibleInTimeline = true,
                syncStatus = SyncStatus.SYNCED,
            ),
        )
        repo.upsert(localRow())

        reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123")

        val row = repo.getById("local_1")!!
        assertEquals(SyncStatus.SYNCED, row.syncStatus)
        assertEquals(false, row.isVisibleInTimeline)
        assertEquals(false, row.autoBackupSuppressed)
    }

    @Test
    fun `skips rows Pass 1 already linked`() = runTest {
        repo.upsert(localRow(status = SyncStatus.SYNCED).copy(cloudId = "a1B2c3D4e5"))
        repo.upsert(cloudRow())

        val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123")

        assertNull(linked)
        assertEquals(SyncStatus.SYNCED, repo.getById("local_1")!!.syncStatus)
        assertNull(repo.getById("local_1")!!.blake3Hash)
        assertTrue(coordinator.redirected.isEmpty())
    }

    @Test
    fun `skips a row that disappeared since the hash request`() = runTest {
        assertNull(reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123"))
        assertTrue(repo.items.isEmpty())
    }

    @Test
    fun `an empty candidate list is not reconciled`() = runTest {
        repo.upsert(localRow())

        assertNull(reconciler.reconcile("local_1", emptyList(), "hash123"))
        assertEquals(SyncStatus.LOCAL_ONLY, repo.getById("local_1")!!.syncStatus)
    }
}
