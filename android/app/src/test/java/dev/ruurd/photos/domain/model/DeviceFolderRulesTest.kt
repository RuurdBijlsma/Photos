package dev.ruurd.photos.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFolderRulesTest {

    @Test
    fun `camera folders under DCIM are backed up by default`() {
        for (path in listOf("DCIM/Camera/", "DCIM/OpenCamera/", "dcim/camera/")) {
            assertTrue(path, DeviceFolderRules.isCameraFolder(path))
            assertTrue(path, DeviceFolderRules.defaultBackupEnabled(path))
        }
    }

    @Test
    fun `screenshots and screen recordings are not backed up by default`() {
        for (path in listOf("DCIM/Screenshots/", "DCIM/Screen recordings/", "Pictures/Screenshots/")) {
            assertFalse(path, DeviceFolderRules.isCameraFolder(path))
            assertFalse(path, DeviceFolderRules.defaultBackupEnabled(path))
        }
    }

    @Test
    fun `other device folders are opt-in unless backUpAllFolders is enabled`() {
        for (path in listOf("Download/", "Pictures/WhatsApp/", "Movies/", null)) {
            assertFalse(DeviceFolderRules.defaultBackupEnabled(path))
            assertTrue(DeviceFolderRules.defaultBackupEnabled(path, backUpAllFolders = true))
        }
    }
}
