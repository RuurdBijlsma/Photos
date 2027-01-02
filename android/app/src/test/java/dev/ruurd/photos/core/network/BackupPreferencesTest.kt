package dev.ruurd.photos.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPreferencesTest {

    @Test
    fun `fresh install defaults to auto backup off with wifi constraints`() {
        val prefs = BackupPreferences()
        assertFalse(prefs.isAutoBackupEnabled)
        assertTrue(prefs.wifiOnly)
        assertFalse(prefs.whileChargingOnly)
        assertFalse(prefs.allowRoaming)
        assertFalse(prefs.backUpAllFolders)
    }
}
