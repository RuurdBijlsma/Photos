package dev.ruurd.photos.features.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore

internal class SessionViewModelStoreHolder : ViewModel() {
    private var activeUserId: Int? = null
    private var store: ViewModelStore? = null
    private val viewerStores = LinkedHashMap<String, ViewModelStore>()

    fun storeForUser(userId: Int): ViewModelStore {
        if (activeUserId != userId) {
            clearAllViewerStores()
            store?.clear()
            store = ViewModelStore()
            activeUserId = userId
        }
        return store!!
    }

    fun viewerStoreForEntry(userId: Int, entryId: String): ViewModelStore {
        storeForUser(userId)
        return viewerStores.getOrPut(entryId) { ViewModelStore() }
    }

    fun clearViewerStore(entryId: String) {
        viewerStores.remove(entryId)?.clear()
    }

    fun clearAllViewerStores() {
        viewerStores.values.forEach { it.clear() }
        viewerStores.clear()
    }

    fun pruneViewerStores(activeEntryIds: Set<String>) {
        val iterator = viewerStores.entries.iterator()
        while (iterator.hasNext()) {
            val (entryId, viewerStore) = iterator.next()
            if (entryId !in activeEntryIds) {
                viewerStore.clear()
                iterator.remove()
            }
        }
    }

    fun clearStore() {
        clearAllViewerStores()
        store?.clear()
        store = null
        activeUserId = null
    }

    override fun onCleared() {
        clearStore()
    }

    companion object {
        val FACTORY: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SessionViewModelStoreHolder() as T
        }
    }
}
