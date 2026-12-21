package dev.ruurd.photos.features.folders

import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.network.dto.SortDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceFoldersViewModelTest {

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
}
