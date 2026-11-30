package dev.ruurd.photos.core.common

import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class MediaRefreshCoordinatorTest {

    private val scope = TestScope(UnconfinedTestDispatcher())

    private fun coordinator(): DefaultMediaRefreshCoordinator = DefaultMediaRefreshCoordinator(
        mediaDetailsRepository = NoopMediaDetailsRepository,
        fullResFileCache = NoopFullResFileStore,
        scope = scope,
    )

    @Test
    fun `an item id redirect anchors the viewer without locking the new id`() {
        val coordinator = coordinator()

        coordinator.onItemIdRedirected(oldMediaId = "local_1", newMediaId = "cloud_c1")

        assertEquals("cloud_c1", coordinator.resolveRedirect("local_1"))
        // A redirect is not a mutation: uploads may start for the merged row.
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))
    }

    @Test
    fun `unredirect rolls back a failed merge`() {
        val coordinator = coordinator()
        coordinator.onItemIdRedirected(oldMediaId = "local_1", newMediaId = "cloud_c1")

        coordinator.unredirect(oldMediaId = "local_1", newMediaId = "cloud_c1")

        assertNull(coordinator.resolveRedirect("local_1"))
    }

    @Test
    fun `unredirect keeps a redirect that a later merge replaced`() {
        val coordinator = coordinator()
        coordinator.onItemIdRedirected(oldMediaId = "local_1", newMediaId = "cloud_c1")
        coordinator.onItemIdRedirected(oldMediaId = "local_1", newMediaId = "cloud_c2")

        coordinator.unredirect(oldMediaId = "local_1", newMediaId = "cloud_c1")

        assertEquals("cloud_c2", coordinator.resolveRedirect("local_1"))
    }

    @Test
    fun `pending rotation blocks uploads until the debounce settles`() {
        val coordinator = coordinator()

        coordinator.setPendingRotation("local_1", pending = true)
        assertTrue(coordinator.hasPendingOrActiveMutation("local_1"))

        coordinator.setPendingRotation("local_1", pending = false)
        assertFalse(coordinator.hasPendingOrActiveMutation("local_1"))
    }

    @Test
    fun `active mutations still report as pending or active`() {
        val coordinator = coordinator()

        coordinator.startMutation("cloud_c1")
        assertTrue(coordinator.hasPendingOrActiveMutation("cloud_c1"))

        coordinator.finishMutation("cloud_c1")
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c1"))
    }

    @Test
    fun `clearing session state drops redirects and pending rotations`() {
        val coordinator = coordinator()
        coordinator.onItemIdRedirected(oldMediaId = "local_1", newMediaId = "cloud_c1")
        coordinator.setPendingRotation("local_2", pending = true)
        coordinator.startMutation("cloud_c2")

        coordinator.clearSessionState()

        assertNull(coordinator.resolveRedirect("local_1"))
        assertFalse(coordinator.hasPendingOrActiveMutation("local_2"))
        assertFalse(coordinator.hasPendingOrActiveMutation("cloud_c2"))
    }
}

private object NoopMediaDetailsRepository : MediaDetailsRepository {
    override fun peek(cloudId: String): MediaDetails? = null
    override suspend fun get(cloudId: String): MediaDetails? = null
    override fun evict(cloudIds: Collection<String>) = Unit
    override fun clear() = Unit
}

private object NoopFullResFileStore : FullResFileStore {
    override fun peek(cloudId: String): File? = null
    override suspend fun get(cloudId: String, fileName: String?): File? = null
    override suspend fun evict(cloudId: String) = Unit
    override suspend fun clear() = Unit
}
