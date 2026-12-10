package dev.ruurd.photos.core.permissions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * `MediaStore.createWriteRequest` for a photo the app wants to rewrite in place. The session root
 * observes [requests] with an `IntentSenderRequest` launcher, calls [consumeRequest] when
 * launching, and reports the outcome through [onResult].
 */
class MediaWriteConsent(private val context: Context) {

    private val _requests = MutableStateFlow<IntentSenderRequest?>(null)
    val requests: StateFlow<IntentSenderRequest?> = _requests.asStateFlow()

    private var pending: CompletableDeferred<Boolean>? = null

    fun hasPermission(uri: Uri): Boolean = context.checkUriPermission(
        uri,
        Process.myPid(),
        Process.myUid(),
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    /** Shows the system confirmation for [uri]. A newer request supersedes an older one as denied. */
    suspend fun request(uri: Uri): Boolean {
        if (hasPermission(uri)) return true

        val request = try {
            IntentSenderRequest.Builder(
                MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender,
            ).build()
        } catch (_: Exception) {
            return false
        }

        pending?.complete(false)
        val deferred = CompletableDeferred<Boolean>()
        pending = deferred
        _requests.value = request
        return try {
            deferred.await()
        } finally {
            if (pending === deferred) {
                pending = null
                _requests.compareAndSet(request, null)
            }
        }
    }

    /** Clears [request] once the Activity launcher starts it so rotations won't re-launch it. */
    fun consumeRequest(request: IntentSenderRequest) {
        _requests.compareAndSet(request, null)
    }

    fun onResult(granted: Boolean) {
        _requests.value = null
        pending?.complete(granted)
        pending = null
    }
}
