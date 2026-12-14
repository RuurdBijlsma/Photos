package dev.ruurd.photos.features.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SessionViewModelStoreHolderTest {

    @Test
    fun `viewerStoreForEntry isolates stores per back stack entry`() {
        val holder = SessionViewModelStoreHolder()

        val entry1Store = holder.viewerStoreForEntry(userId = 1, entryId = "entry-1")
        val entry2Store = holder.viewerStoreForEntry(userId = 1, entryId = "entry-2")

        assertNotSame(entry1Store, entry2Store)
        assertSame(entry1Store, holder.viewerStoreForEntry(userId = 1, entryId = "entry-1"))

        val vm1 = ViewModelProvider(entry1Store, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]
        val vm2 = ViewModelProvider(entry2Store, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]

        assertNotSame(vm1, vm2)
        assertEquals(0, vm1.clearedCount)
        assertEquals(0, vm2.clearedCount)
    }

    @Test
    fun `pruneViewerStores clears popped entries while keeping suspended ancestor stores`() {
        val holder = SessionViewModelStoreHolder()

        val rootStore = holder.viewerStoreForEntry(userId = 1, entryId = "root")
        val albumStore = holder.viewerStoreForEntry(userId = 1, entryId = "album")
        val rootVm = ViewModelProvider(rootStore, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]
        val albumVm = ViewModelProvider(albumStore, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]

        holder.pruneViewerStores(activeEntryIds = setOf("root"))

        assertEquals(0, rootVm.clearedCount)
        assertEquals(1, albumVm.clearedCount)
        assertSame(rootStore, holder.viewerStoreForEntry(userId = 1, entryId = "root"))
        assertNotSame(albumStore, holder.viewerStoreForEntry(userId = 1, entryId = "album"))
    }

    @Test
    fun `clearViewerStore clears only the specified entry`() {
        val holder = SessionViewModelStoreHolder()

        val storeA = holder.viewerStoreForEntry(userId = 1, entryId = "a")
        val storeB = holder.viewerStoreForEntry(userId = 1, entryId = "b")
        val vmA = ViewModelProvider(storeA, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]
        val vmB = ViewModelProvider(storeB, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]

        holder.clearViewerStore("a")

        assertEquals(1, vmA.clearedCount)
        assertEquals(0, vmB.clearedCount)
        assertNotSame(storeA, holder.viewerStoreForEntry(userId = 1, entryId = "a"))
        assertSame(storeB, holder.viewerStoreForEntry(userId = 1, entryId = "b"))
    }

    @Test
    fun `switching user or calling clearStore clears all viewer and session stores`() {
        val holder = SessionViewModelStoreHolder()

        val sessionStore1 = holder.storeForUser(1)
        val viewerStore1 = holder.viewerStoreForEntry(1, "entry-1")
        val viewerStore2 = holder.viewerStoreForEntry(1, "entry-2")
        val sessionVm = ViewModelProvider(sessionStore1, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]
        val viewerVm1 = ViewModelProvider(viewerStore1, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]
        val viewerVm2 = ViewModelProvider(viewerStore2, TrackingViewModel.FACTORY)[TrackingViewModel::class.java]

        val sessionStore2 = holder.storeForUser(2)

        assertNotSame(sessionStore1, sessionStore2)
        assertEquals(1, sessionVm.clearedCount)
        assertEquals(1, viewerVm1.clearedCount)
        assertEquals(1, viewerVm2.clearedCount)

        val viewerStoreUser2 = holder.viewerStoreForEntry(2, "entry-1")
        val viewerVmUser2 = ViewModelProvider(
            viewerStoreUser2,
            TrackingViewModel.FACTORY,
        )[TrackingViewModel::class.java]

        holder.clearStore()

        assertEquals(1, viewerVmUser2.clearedCount)
    }

    private class TrackingViewModel : ViewModel() {
        var clearedCount = 0
            private set

        override fun onCleared() {
            clearedCount++
        }

        companion object {
            val FACTORY = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TrackingViewModel() as T
            }
        }
    }
}
