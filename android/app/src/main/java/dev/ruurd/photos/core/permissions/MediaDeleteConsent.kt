package dev.ruurd.photos.core.permissions

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.core.net.toUri
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.DefaultAppDispatchers
import dev.ruurd.photos.domain.repository.DeviceMediaDeleter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/**
 * `MediaStore.createDeleteRequest` for a batch of photos and videos. The session root observes
 * [requests] with an `IntentSenderRequest` launcher, calls [consumeRequest] when launching, and
 * reports the outcome through [onResult].
 *
 * `minSdk = 35`, so the batch request always exists and no pre-API-30 fallback is needed.
 */
class MediaDeleteConsent(
    context: Context,
    private val dispatchers: AppDispatchers = DefaultAppDispatchers(),
) : DeviceMediaDeleter {

    private val resolver = context.applicationContext.contentResolver

    private val _requests = MutableStateFlow<IntentSenderRequest?>(null)
    val requests: StateFlow<IntentSenderRequest?> = _requests.asStateFlow()

    /** Serializes whole delete flows so a second one cannot cancel an active chunk. */
    private val flowLock = Mutex()
    private val pendingLock = Any()

    private var pending: CompletableDeferred<Boolean>? = null

    override suspend fun requestDelete(
        contentUris: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit,
    ): List<String> = flowLock.withLock {
        val distinctUris = contentUris.distinct()
        if (distinctUris.isEmpty()) return@withLock emptyList()

        // A dead URI makes the system prompt fail for the whole chunk, so settle those first and
        // never let them consume slots in MediaStore.createDeleteRequest batches.
        val (gone, present) = withContext(dispatchers.io) { distinctUris.partition(::isGone) }
        val confirmed = mutableListOf<String>()
        if (gone.isNotEmpty()) {
            confirmed += gone
            for (goneChunk in gone.chunked(CHUNK_SIZE)) {
                onChunkConfirmed(goneChunk)
            }
        }
        for (chunk in present.chunked(CHUNK_SIZE)) {
            if (!requestChunk(chunk.map { it.toUri() })) break
            confirmed += chunk
            onChunkConfirmed(chunk)
        }
        confirmed
    }

    /**
     * Only [FileNotFoundException] proves the item is already missing from MediaStore or disk.
     * Under Android 14+ partial access (`READ_MEDIA_VISUAL_USER_SELECTED`), `ContentResolver.query`
     * silently returns 0 rows for ungranted items instead of throwing, so we open a descriptor to
     * distinguish a missing file from a revoked/partial grant (`SecurityException`).
     */
    private fun isGone(contentUri: String): Boolean = try {
        resolver.openAssetFileDescriptor(contentUri.toUri(), "r")?.use { }
        false
    } catch (_: FileNotFoundException) {
        true
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }

    private suspend fun requestChunk(uris: List<Uri>): Boolean {
        val request = withContext(dispatchers.io) {
            try {
                IntentSenderRequest.Builder(
                    MediaStore.createDeleteRequest(resolver, uris).intentSender,
                ).build()
            } catch (_: Exception) {
                null
            }
        } ?: return false

        val deferred = CompletableDeferred<Boolean>()
        val previous = synchronized(pendingLock) {
            val old = pending
            pending = deferred
            _requests.value = request
            old
        }
        previous?.complete(false)
        return try {
            deferred.await()
        } finally {
            synchronized(pendingLock) {
                if (pending === deferred) {
                    pending = null
                    _requests.compareAndSet(request, null)
                }
            }
        }
    }

    /** Clears [request] once the Activity launcher starts it so rotations won't re-launch it. */
    fun consumeRequest(request: IntentSenderRequest) {
        _requests.compareAndSet(request, null)
    }

    fun onResult(granted: Boolean) {
        val toComplete = synchronized(pendingLock) {
            _requests.value = null
            pending.also { pending = null }
        }
        toComplete?.complete(granted)
    }

    private companion object {
        /** Keeps the `IntentSender` extras below the Binder transaction limit. */
        const val CHUNK_SIZE = 350
    }
}
