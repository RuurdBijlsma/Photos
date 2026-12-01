package dev.ruurd.photos.work

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import dev.ruurd.photos.core.network.BackupPreferences

fun interface BackupConstraintChecker {
    fun matches(preferences: BackupPreferences): Boolean
}

class AndroidBackupConstraintChecker(context: Context) : BackupConstraintChecker {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val batteryManager = appContext.getSystemService(BatteryManager::class.java)

    override fun matches(preferences: BackupPreferences): Boolean {
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        val hasValidatedInternet =
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!hasValidatedInternet) return false

        if (preferences.wifiOnly) {
            val isUnmetered =
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                    !connectivityManager.isActiveNetworkMetered
            if (!isUnmetered) return false
        } else if (!preferences.allowRoaming) {
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)) {
                return false
            }
        }

        if (preferences.whileChargingOnly && batteryManager?.isCharging != true) {
            return false
        }

        return true
    }
}
