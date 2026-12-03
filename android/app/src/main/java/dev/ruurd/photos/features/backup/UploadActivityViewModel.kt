package dev.ruurd.photos.features.backup

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.dao.UploadQueueItemProjection
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.core.database.entity.UploadHistoryOutcome
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.domain.model.UploadActivityFormatting
import dev.ruurd.photos.domain.repository.AuthRepository
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

enum class UploadActivityFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    FAILED("Failed"),
    HISTORY("History"),
}

@Immutable
data class ActiveUploadItemUiModel(
    val mediaId: String,
    val localContentUri: String,
    val cloudId: String?,
    val fileName: String,
    val bucketName: String?,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val status: UploadStatus,
    val isManual: Boolean,
    val totalBytes: Long,
    val bytesUploaded: Long,
    val progress: Float?,
    val statusLabel: String,
    val detailLabel: String,
    val updatedAtLabel: String,
)

@Immutable
data class FailedUploadItemUiModel(
    val mediaId: String,
    val localContentUri: String,
    val cloudId: String?,
    val fileName: String,
    val bucketName: String?,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val isManual: Boolean,
    val sizeLabel: String,
    val attempts: Int,
    val errorSummary: String,
    val rawError: String?,
    val updatedAtLabel: String,
)

@Immutable
data class HistoryUploadItemUiModel(
    val historyId: Long,
    val mediaId: String,
    val cloudId: String?,
    val localContentUri: String?,
    val fileName: String,
    val bucketName: String?,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val sizeLabel: String,
    val isManual: Boolean,
    val outcome: UploadHistoryOutcome,
    val outcomeLabel: String,
    val completedAtLabel: String,
)

@Immutable
data class UploadActivityUiState(
    val isLoading: Boolean = true,
    val serverUrl: String = "",
    val selectedFilter: UploadActivityFilter = UploadActivityFilter.ALL,
    val activeItems: ImmutableList<ActiveUploadItemUiModel> = persistentListOf(),
    val failedItems: ImmutableList<FailedUploadItemUiModel> = persistentListOf(),
    val historyItems: ImmutableList<HistoryUploadItemUiModel> = persistentListOf(),
    val activeInFlightCount: Int = 0,
    val queuedCount: Int = 0,
    val activeUploadedBytes: Long = 0L,
    val activeTotalBytes: Long = 0L,
) {
    val activeProgressFraction: Float?
        get() = if (activeInFlightCount > 0 && activeTotalBytes > 0L) {
            (activeUploadedBytes.toFloat() / activeTotalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
}

class UploadActivityViewModel(
    authRepository: AuthRepository,
    private val uploadQueueStore: UploadQueueStore,
    private val uploadHistoryStore: UploadHistoryStore,
    private val localMediaInfoSource: LocalMediaInfoSource,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
    private val dispatchers: AppDispatchers,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val selectedFilter = MutableStateFlow(UploadActivityFilter.ALL)
    private val resolvedDisplayNames = MutableStateFlow<Map<String, String>>(emptyMap())
    private val attemptedUris = HashSet<String>()

    init {
        viewModelScope.launch {
            uploadQueueStore.observeQueueDetails().collect { items ->
                resolveMissingNames(
                    items.mapNotNull { item ->
                        item.localContentUri.takeIf { item.fileName.isNullOrBlank() }
                    },
                )
            }
        }
        viewModelScope.launch {
            uploadHistoryStore.observeRecent().collect { items ->
                resolveMissingNames(
                    items.mapNotNull { item ->
                        item.localContentUri?.takeIf { item.fileName.isNullOrBlank() }
                    },
                )
            }
        }
    }

    val uiState: StateFlow<UploadActivityUiState> = combine(
        authRepository.serverUrl,
        uploadQueueStore.observeQueueDetails(),
        uploadHistoryStore.observeRecent(),
        resolvedDisplayNames,
        selectedFilter,
    ) { serverUrl, queueItems, historyEntities, names, filter ->
        val currentNow = nowMs()
        val activeList = ArrayList<ActiveUploadItemUiModel>()
        val failedList = ArrayList<FailedUploadItemUiModel>()
        var inFlightCount = 0
        var queuedCount = 0
        var totalBytes = 0L
        var uploadedBytes = 0L

        for (item in queueItems) {
            if (item.status == UploadStatus.FAILED) {
                failedList += item.toFailedUiModel(names, currentNow)
            } else {
                val activeModel = item.toActiveUiModel(names, currentNow)
                activeList += activeModel
                if (item.status.isActiveTransfer) {
                    inFlightCount++
                } else {
                    queuedCount++
                }
                val itemTotal = item.totalBytes.coerceAtLeast(0L)
                totalBytes += itemTotal
                uploadedBytes += when (item.status) {
                    UploadStatus.UPLOADED_PENDING_SYNC -> itemTotal
                    UploadStatus.UPLOADING -> item.bytesUploaded.coerceIn(0L, itemTotal)
                    else -> 0L
                }
            }
        }

        val historyList = historyEntities.map { it.toHistoryUiModel(names, currentNow) }

        UploadActivityUiState(
            isLoading = false,
            serverUrl = serverUrl,
            selectedFilter = filter,
            activeItems = activeList.toPersistentList(),
            failedItems = failedList.toPersistentList(),
            historyItems = historyList.toPersistentList(),
            activeInFlightCount = inFlightCount,
            queuedCount = queuedCount,
            activeUploadedBytes = uploadedBytes,
            activeTotalBytes = totalBytes,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UploadActivityUiState())

    fun selectFilter(filter: UploadActivityFilter) {
        selectedFilter.value = filter
    }

    fun backUpNow() {
        viewModelScope.launch { enqueueBackupUseCase.backUpNow() }
    }

    fun retryAllFailed() {
        viewModelScope.launch { enqueueBackupUseCase.retryFailed() }
    }

    fun retryItem(mediaId: String) {
        viewModelScope.launch { enqueueBackupUseCase.retryItem(mediaId) }
    }

    fun dismissQueueItem(mediaId: String) {
        viewModelScope.launch { enqueueBackupUseCase.dismissQueueItem(mediaId) }
    }

    fun deleteHistoryItem(historyId: Long) {
        viewModelScope.launch { uploadHistoryStore.deleteById(historyId) }
    }

    fun clearHistory() {
        viewModelScope.launch { uploadHistoryStore.clearAll() }
    }

    private fun resolveMissingNames(uris: List<String>) {
        val pending = uris.filter { attemptedUris.add(it) }
        if (pending.isEmpty()) return

        viewModelScope.launch(dispatchers.io) {
            val found = HashMap<String, String>()
            for (uri in pending) {
                val name = localMediaInfoSource.readDisplayName(uri)
                if (!name.isNullOrBlank()) {
                    found[uri] = name
                }
            }
            if (found.isNotEmpty()) {
                resolvedDisplayNames.update { current -> current + found }
            }
        }
    }

    private fun UploadQueueItemProjection.toActiveUiModel(
        names: Map<String, String>,
        currentNow: Long,
    ): ActiveUploadItemUiModel {
        val video = isVideo == true
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: names[localContentUri]
            ?: fallbackTitle(bucketName, video)
        val progress = if (status == UploadStatus.UPLOADING && totalBytes > 0L) {
            (bytesUploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
        val statusLabel = when (status) {
            UploadStatus.UPLOADING -> "Uploading"
            UploadStatus.HASHING -> "Checking fingerprint"
            UploadStatus.UPLOADED_PENDING_SYNC -> "Finishing on server"
            UploadStatus.QUEUED -> if (isManual) "Queued (manual)" else "Waiting in queue"
            UploadStatus.FAILED -> "Failed"
        }
        val detailLabel = when {
            status == UploadStatus.UPLOADING && totalBytes > 0L -> {
                val pct = ((progress ?: 0f) * 100f).roundToInt().coerceIn(0, 100)
                val uploadedStr = UploadActivityFormatting.formatBytes(bytesUploaded)
                val totalStr = UploadActivityFormatting.formatBytes(totalBytes)
                "$uploadedStr / $totalStr · $pct%"
            }

            totalBytes > 0L -> buildString {
                append(statusLabel)
                append(" · ")
                append(UploadActivityFormatting.formatBytes(totalBytes))
            }

            else -> statusLabel
        }
        return ActiveUploadItemUiModel(
            mediaId = mediaId,
            localContentUri = localContentUri,
            cloudId = cloudId,
            fileName = resolvedName,
            bucketName = bucketName,
            isVideo = video,
            hasThumbnails = hasThumbnails == true,
            status = status,
            isManual = isManual,
            totalBytes = totalBytes,
            bytesUploaded = bytesUploaded,
            progress = progress,
            statusLabel = statusLabel,
            detailLabel = detailLabel,
            updatedAtLabel = UploadActivityFormatting.formatTimestamp(
                timestampMs = updatedAtMs,
                nowMs = currentNow,
                locale = Locale.getDefault(),
            ),
        )
    }

    private fun UploadQueueItemProjection.toFailedUiModel(
        names: Map<String, String>,
        currentNow: Long,
    ): FailedUploadItemUiModel {
        val video = isVideo == true
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: names[localContentUri]
            ?: fallbackTitle(bucketName, video)
        return FailedUploadItemUiModel(
            mediaId = mediaId,
            localContentUri = localContentUri,
            cloudId = cloudId,
            fileName = resolvedName,
            bucketName = bucketName,
            isVideo = video,
            hasThumbnails = hasThumbnails == true,
            isManual = isManual,
            sizeLabel = UploadActivityFormatting.formatBytes(totalBytes),
            attempts = attempts,
            errorSummary = UploadActivityFormatting.humanReadableError(lastError),
            rawError = lastError?.takeIf { it.isNotBlank() },
            updatedAtLabel = UploadActivityFormatting.formatTimestamp(
                timestampMs = updatedAtMs,
                nowMs = currentNow,
                locale = Locale.getDefault(),
            ),
        )
    }

    private fun UploadHistoryEntity.toHistoryUiModel(
        names: Map<String, String>,
        currentNow: Long,
    ): HistoryUploadItemUiModel {
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: localContentUri?.let(names::get)
            ?: fallbackTitle(bucketName, isVideo)
        val outcomeLabel = when (outcome) {
            UploadHistoryOutcome.UPLOADED -> "Backed up"
            UploadHistoryOutcome.DEDUPLICATED -> "Already on server"
        }
        return HistoryUploadItemUiModel(
            historyId = id,
            mediaId = mediaId,
            cloudId = cloudId,
            localContentUri = localContentUri,
            fileName = resolvedName,
            bucketName = bucketName,
            isVideo = isVideo,
            hasThumbnails = hasThumbnails,
            sizeLabel = UploadActivityFormatting.formatBytes(sizeBytes),
            isManual = isManual,
            outcome = outcome,
            outcomeLabel = outcomeLabel,
            completedAtLabel = UploadActivityFormatting.formatTimestamp(
                timestampMs = completedAtMs,
                nowMs = currentNow,
                locale = Locale.getDefault(),
            ),
        )
    }

    private fun fallbackTitle(bucketName: String?, isVideo: Boolean): String {
        val kind = if (isVideo) "Video" else "Photo"
        return if (!bucketName.isNullOrBlank()) "$bucketName $kind" else kind
    }
}
