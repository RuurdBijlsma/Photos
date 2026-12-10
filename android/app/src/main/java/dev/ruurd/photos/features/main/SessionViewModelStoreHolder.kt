package dev.ruurd.photos.features.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore

internal class SessionViewModelStoreHolder : ViewModel() {
    private var activeUserId: Int? = null
    private var store: ViewModelStore? = null
    private var viewerStore: ViewModelStore? = null

    fun storeForUser(userId: Int): ViewModelStore {
        if (activeUserId != userId) {
            viewerStore?.clear()
            viewerStore = null
            store?.clear()
            store = ViewModelStore()
            activeUserId = userId
        }
        return store!!
    }

    fun viewerStoreForUser(userId: Int): ViewModelStore {
        storeForUser(userId)
        if (viewerStore == null) {
            viewerStore = ViewModelStore()
        }
        return viewerStore!!
    }

    fun clearViewerStore() {
        viewerStore?.clear()
        viewerStore = null
    }

    fun clearStore() {
        viewerStore?.clear()
        viewerStore = null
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
