package dev.ruurd.photos.features.folders

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DeviceFoldersViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun folder(
        id: String,
        name: String,
        path: String,
        count: Int,
    ) = DeviceFolderSummary(
        bucketId = id,
        displayName = name,
        relativePath = path,
        backupEnabled = false,
        itemCount = count,
        backedUpCount = 0,
        coverLocalContentUri = null,
        coverCloudId = null,
    )

    @Test
    fun `sortAndFilterFolders filters empty folders, sorts by count or name, and searches name or path`() {
        val folders = listOf(
            folder("1", "Camera", "DCIM/Camera/", 678),
            folder("2", "Screenshots", "Pictures/Screenshots/", 311),
            folder("3", "Empty", "DCIM/Empty/", 0),
            folder("4", "book covers", "Download/Books/", 25),
        )

        assertEquals(
            listOf("Camera", "Screenshots", "book covers"),
            sortAndFilterFolders(folders, DeviceFolderSortField.ITEM_COUNT, SortDirection.Desc, "")
                .map { it.displayName },
        )
        assertEquals(
            listOf("book covers", "Screenshots", "Camera"),
            sortAndFilterFolders(folders, DeviceFolderSortField.ITEM_COUNT, SortDirection.Asc, "")
                .map { it.displayName },
        )
        assertEquals(
            listOf("book covers", "Camera", "Screenshots"),
            sortAndFilterFolders(folders, DeviceFolderSortField.NAME, SortDirection.Asc, "")
                .map { it.displayName },
        )
        assertEquals(
            listOf("Screenshots", "Camera", "book covers"),
            sortAndFilterFolders(folders, DeviceFolderSortField.NAME, SortDirection.Desc, "")
                .map { it.displayName },
        )
        assertEquals(
            listOf("Screenshots"),
            sortAndFilterFolders(folders, DeviceFolderSortField.ITEM_COUNT, SortDirection.Desc, " pictures ")
                .map { it.displayName },
        )
    }

    @Test
    fun `view mode is restored from preferences and toggle persists it`() = testScope.runTest {
        val source = InMemoryCollectionViewModePreferencesSource()
        source.setListView(CollectionViewScreen.DEVICE_FOLDERS, true)
        val viewModel = DeviceFoldersViewModel(
            deviceFolderRepository = FakeDeviceFolderRepository(),
            backupPreferencesSource = FakeBackupPreferencesSource(),
            collectionViewModePreferencesSource = source,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.isListView)

        viewModel.toggleViewMode()
        runCurrent()
        assertFalse(viewModel.uiState.value.isListView)
        assertFalse(source.preferences.value.isListView(CollectionViewScreen.DEVICE_FOLDERS))

        viewModel.viewModelScope.cancel()
    }

    private class FakeDeviceFolderRepository : DeviceFolderRepository {
        override fun observeAllFolders(): Flow<List<DeviceFolderEntity>> = flowOf(emptyList())
        override fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>> = flowOf(emptyList())
        override suspend fun getFolder(bucketId: String): DeviceFolderEntity? = null
        override suspend fun upsertAll(folders: List<DeviceFolderEntity>) = Unit
        override suspend fun setBackupEnabled(bucketId: String, enabled: Boolean) = Unit
    }

    private class FakeBackupPreferencesSource : BackupPreferencesSource {
        override val preferences: StateFlow<BackupPreferences> = MutableStateFlow(BackupPreferences())
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setWhileChargingOnly(enabled: Boolean) = Unit
        override suspend fun setAllowRoaming(enabled: Boolean) = Unit
    }
}
