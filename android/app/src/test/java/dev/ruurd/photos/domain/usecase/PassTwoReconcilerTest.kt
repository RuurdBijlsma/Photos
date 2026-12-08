package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.testing.FakeMediaRepository
import dev.ruurd.photos.testing.FakePendingAlbumStore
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
    private val pendingStore = FakePendingAlbumStore(mediaLookup = { repo.items[it] })
    private val reconciler = PassTwoReconciler(repo, coordinator, pendingStore)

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
        syncStatus = status,
    )

    private fun cloudRow(cloudId: String = "a1B2c3D4e5", id: String = "cloud_$cloudId") = MediaEntity(
        id = id,
        cloudId = cloudId,
        sizeBytes = 1024L,
        ratio = 1.5f,
        sortTimestamp = 1_730_000_000_000L,
        yearMonth = 202410,
        syncStatus = SyncStatus.CLOUD_ONLY,
    )

    @Test
    fun `merges into an unlinked cloud-only row, reassigns pending album additions, and redirects viewer`() =
        runTest {
            repo.upsert(localRow())
            repo.upsert(cloudRow())
            pendingStore.insertAllIgnore(
                listOf(
                    PendingAlbumAdditionEntity("local_1", "alb1", 10L),
                    PendingAlbumAdditionEntity("local_1", "alb2", 20L),
                    PendingAlbumAdditionEntity("cloud_a1B2c3D4e5", "alb2", 5L),
                ),
            )

            val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123")

            assertEquals("a1B2c3D4e5", linked)
            assertNull(repo.getById("local_1"))

            val merged = repo.getById("cloud_a1B2c3D4e5")!!
            assertEquals(SyncStatus.SYNCED, merged.syncStatus)
            assertEquals("content://media/external/images/media/1", merged.localContentUri)
            assertEquals("camera", merged.bucketId)
            assertEquals("hash123", merged.blake3Hash)
            assertEquals(1, repo.items.size)
            assertEquals(listOf("local_1" to "cloud_a1B2c3D4e5"), coordinator.redirected)
            assertTrue(coordinator.unredirected.isEmpty())
            assertEquals(listOf("cloud_a1B2c3D4e5"), pendingStore.getByAlbumId("alb1").map { it.mediaId })
            assertEquals(listOf("cloud_a1B2c3D4e5"), pendingStore.getByAlbumId("alb2").map { it.mediaId })
        }

    @Test
    fun `links the local row when no cloud-only row exists yet and keeps pending album addition flushable`() =
        runTest {
            repo.upsert(localRow())
            pendingStore.insertAllIgnore(listOf(PendingAlbumAdditionEntity("local_1", "alb1", 10L)))

            val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5", "other"), "hash123")

            assertEquals("a1B2c3D4e5", linked)
            val row = repo.getById("local_1")!!
            assertEquals(SyncStatus.SYNCED, row.syncStatus)
            assertEquals("a1B2c3D4e5", row.cloudId)
            assertEquals("hash123", row.blake3Hash)
            assertTrue(coordinator.redirected.isEmpty())
            assertEquals(listOf("a1B2c3D4e5"), pendingStore.getFlushable().map { it.cloudId })
        }

    @Test
    fun `links a duplicate local copy as synced when the cloud item is already synced elsewhere`() =
        runTest {
            repo.upsert(
                MediaEntity(
                    id = "cloud_a1B2c3D4e5",
                    cloudId = "a1B2c3D4e5",
                    localContentUri = "other/uri",
                    syncStatus = SyncStatus.SYNCED,
                ),
            )
            repo.upsert(localRow())

            val linked = reconciler.reconcile("local_1", listOf("a1B2c3D4e5"), "hash123")

            assertEquals("a1B2c3D4e5", linked)
            val row = repo.getById("local_1")!!
            assertEquals(SyncStatus.SYNCED, row.syncStatus)
            assertEquals("a1B2c3D4e5", row.cloudId)
            assertEquals("hash123", row.blake3Hash)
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
