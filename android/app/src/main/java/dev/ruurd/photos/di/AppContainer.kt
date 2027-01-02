package dev.ruurd.photos.di

import android.app.ActivityManager
import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.useWriterConnection
import androidx.work.WorkerFactory
import coil3.ImageLoader
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.Blake3Hasher
import dev.ruurd.photos.core.common.ContentResolverBlake3Hasher
import dev.ruurd.photos.core.common.DefaultAppDispatchers
import dev.ruurd.photos.core.common.DefaultMediaFileSharer
import dev.ruurd.photos.core.common.DefaultMediaRefreshCoordinator
import dev.ruurd.photos.core.common.MediaFileSharer
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.AlbumDao
import dev.ruurd.photos.core.database.dao.DailyCardDao
import dev.ruurd.photos.core.database.dao.DeviceFolderDao
import dev.ruurd.photos.core.database.dao.MediaDao
import dev.ruurd.photos.core.database.dao.PendingAlbumAdditionDao
import dev.ruurd.photos.core.database.dao.UploadHistoryDao
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.image.FullResFileStore
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.ShareCache
import dev.ruurd.photos.core.navigation.ViewerSource
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.MapPreferencesSource
import dev.ruurd.photos.core.network.NetworkMonitor
import dev.ruurd.photos.core.network.SearchPreferencesSource
import dev.ruurd.photos.core.network.SessionManager
import dev.ruurd.photos.core.network.UploadTicketProvider
import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.cookie.PersistentCookieJar
import dev.ruurd.photos.core.network.discovery.LanServerScanner
import dev.ruurd.photos.core.network.interceptor.DynamicBaseUrlInterceptor
import dev.ruurd.photos.core.network.tus.TusUploadClient
import dev.ruurd.photos.core.permissions.MediaDeleteConsent
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.core.state.BootstrapState
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoSource
import dev.ruurd.photos.data.datasource.local.MediaStoreUploadFiles
import dev.ruurd.photos.data.repository.AlbumProjectionSource
import dev.ruurd.photos.data.repository.AlbumRepositoryImpl
import dev.ruurd.photos.data.repository.AuthRepositoryImpl
import dev.ruurd.photos.data.repository.BinRepositoryImpl
import dev.ruurd.photos.data.repository.CameraRepositoryImpl
import dev.ruurd.photos.data.repository.DailyCardRepositoryImpl
import dev.ruurd.photos.data.repository.DeviceFolderProjectionSource
import dev.ruurd.photos.data.repository.DeviceFolderRepositoryImpl
import dev.ruurd.photos.data.repository.ExploreRepositoryImpl
import dev.ruurd.photos.data.repository.MapRepositoryImpl
import dev.ruurd.photos.data.repository.MediaDetailsRepositoryImpl
import dev.ruurd.photos.data.repository.MediaMutationRepositoryImpl
import dev.ruurd.photos.data.repository.MediaRepositoryImpl
import dev.ruurd.photos.data.repository.PeopleRepositoryImpl
import dev.ruurd.photos.data.repository.PersonProjectionSource
import dev.ruurd.photos.data.repository.RemoteMediaHydrator
import dev.ruurd.photos.data.repository.RoomPendingAlbumStore
import dev.ruurd.photos.data.repository.SearchRepositoryImpl
import dev.ruurd.photos.data.repository.TimelineProjectionStore
import dev.ruurd.photos.data.repository.UploadHistoryRepositoryImpl
import dev.ruurd.photos.data.repository.UploadQueueRepositoryImpl
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.AuthRepository
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.BinRepository
import dev.ruurd.photos.domain.repository.CameraRepository
import dev.ruurd.photos.domain.repository.DailyCardRepository
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.domain.repository.MapRepository
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import dev.ruurd.photos.domain.repository.PeopleRepository
import dev.ruurd.photos.domain.repository.SearchRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.EditMediaDateTimeUseCase
import dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.FreeUpSpaceUseCase
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.ObserveTimelineUseCase
import dev.ruurd.photos.domain.usecase.PassTwoReconciler
import dev.ruurd.photos.domain.usecase.PendingAlbumFlusher
import dev.ruurd.photos.domain.usecase.RotateMediaUseCase
import dev.ruurd.photos.domain.usecase.ScanLocalMediaUseCase
import dev.ruurd.photos.domain.usecase.SyncTimelineUseCase
import dev.ruurd.photos.features.albums.AlbumDetailViewModel
import dev.ruurd.photos.features.albums.AlbumPickerViewModel
import dev.ruurd.photos.features.albums.AlbumsViewModel
import dev.ruurd.photos.features.auth.AuthViewModel
import dev.ruurd.photos.features.backup.BackupDeviceFoldersViewModel
import dev.ruurd.photos.features.backup.BackupSettingsViewModel
import dev.ruurd.photos.features.backup.FreeUpSpaceViewModel
import dev.ruurd.photos.features.backup.UploadActivityViewModel
import dev.ruurd.photos.features.bin.BinViewModel
import dev.ruurd.photos.features.cameras.CameraDetailViewModel
import dev.ruurd.photos.features.cameras.CamerasViewModel
import dev.ruurd.photos.features.explore.ExploreViewModel
import dev.ruurd.photos.features.folders.DeviceFolderDetailViewModel
import dev.ruurd.photos.features.folders.DeviceFoldersViewModel
import dev.ruurd.photos.features.main.MainViewModel
import dev.ruurd.photos.features.map.MapViewModel
import dev.ruurd.photos.features.onboarding.OnboardingViewModel
import dev.ruurd.photos.features.people.PeopleViewModel
import dev.ruurd.photos.features.people.PersonDetailViewModel
import dev.ruurd.photos.features.places.LocationDetailViewModel
import dev.ruurd.photos.features.search.SearchViewModel
import dev.ruurd.photos.features.timeline.TimelineViewModel
import dev.ruurd.photos.features.viewer.MediaViewerViewModel
import dev.ruurd.photos.features.viewer.components.LocalMotionPhotoReaderSource
import dev.ruurd.photos.features.viewer.components.MiniMapSnapshotRenderer
import dev.ruurd.photos.features.viewer.components.MotionPhotoCacheStore
import dev.ruurd.photos.work.AndroidBackupConstraintChecker
import dev.ruurd.photos.work.PhotosWorkerFactory
import dev.ruurd.photos.work.UploadQueueRunner
import dev.ruurd.photos.work.WorkManagerBackupScheduler
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

interface AppContainer {
    val dispatchers: AppDispatchers
    val database: AppDatabase
    val mediaDao: MediaDao
    val deviceFolderDao: DeviceFolderDao
    val uploadQueueDao: UploadQueueDao
    val uploadHistoryDao: UploadHistoryDao
    val albumDao: AlbumDao
    val pendingAlbumAdditionDao: PendingAlbumAdditionDao
    val dailyCardDao: DailyCardDao
    val sessionManager: SessionManager
    val cookieJar: PersistentCookieJar
    val okHttpClient: OkHttpClient
    val photosApiService: PhotosApiService
    val authRepository: AuthRepository
    val mediaRepository: MediaRepository
    val deviceFolderRepository: DeviceFolderRepository
    val pendingAlbumStore: PendingAlbumStore
    val albumRepository: AlbumRepository
    val pendingAlbumFlusher: PendingAlbumFlusher
    val localMediaStore: LocalMediaStore
    val scanLocalMediaUseCase: ScanLocalMediaUseCase
    val syncTimelineUseCase: SyncTimelineUseCase
    val observeTimelineUseCase: ObserveTimelineUseCase
    val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase
    val networkMonitor: NetworkMonitor
    val lanServerScanner: LanServerScanner
    val imageLoader: ImageLoader
    val memoryCacheKeyRegistry: MemoryCacheKeyRegistry
    val mediaImageRevisions: MediaImageRevisions
    val mediaRefreshCoordinator: MediaRefreshCoordinator
    val mediaWriteConsent: MediaWriteConsent
    val mediaDeleteConsent: MediaDeleteConsent
    val timelineProjectionStore: TimelineProjectionSource
    val remoteMediaHydrator: RemoteMediaHydrator
    val bootstrapState: BootstrapState
    val mediaDetailsRepository: MediaDetailsRepository
    val peopleRepository: PeopleRepository
    val fullResFileCache: FullResFileStore
    val shareCache: ShareCache
    val motionPhotoCache: MotionPhotoCacheStore
    val localMotionPhotoReader: LocalMotionPhotoReaderSource
    val localMediaInfoReader: LocalMediaInfoSource
    val mediaFileSharer: MediaFileSharer
    val cameraRepository: CameraRepository
    val binRepository: BinRepository
    val searchRepository: SearchRepository
    val mapRepository: MapRepository
    val exploreRepository: ExploreRepository
    val dailyCardRepository: DailyCardRepository
    val videoPreferencesStore: VideoPreferencesSource
    val gridScalePreferencesSource: GridScalePreferencesSource
    val searchPreferencesSource: SearchPreferencesSource
    val mapPreferencesSource: MapPreferencesSource
    val collectionViewModePreferencesSource: CollectionViewModePreferencesSource
    val backupPreferencesStore: BackupPreferencesSource
    val uploadQueueStore: UploadQueueStore
    val uploadHistoryStore: UploadHistoryStore
    val blake3Hasher: Blake3Hasher
    val uploadFiles: MediaStoreUploadFiles
    val tusUploadClient: TusUploadClient
    val backupWorkScheduler: BackupWorkScheduler
    val enqueueBackupUseCase: EnqueueBackupUseCase
    val deleteMediaUseCase: DeleteMediaUseCase
    val freeUpSpaceUseCase: FreeUpSpaceUseCase
    val uploadQueueRunner: UploadQueueRunner
    val workerFactory: WorkerFactory

    fun authViewModelFactory(): ViewModelProvider.Factory
    fun onboardingViewModelFactory(): ViewModelProvider.Factory
    fun mainViewModelFactory(): ViewModelProvider.Factory
    fun timelineViewModelFactory(): ViewModelProvider.Factory
    fun deviceFoldersViewModelFactory(): ViewModelProvider.Factory
    fun deviceFolderDetailViewModelFactory(bucketId: String): ViewModelProvider.Factory
    fun albumsViewModelFactory(): ViewModelProvider.Factory
    fun albumDetailViewModelFactory(
        albumId: String,
        startEditingTitle: Boolean = false,
    ): ViewModelProvider.Factory
    fun albumPickerViewModelFactory(): ViewModelProvider.Factory
    fun camerasViewModelFactory(): ViewModelProvider.Factory
    fun cameraDetailViewModelFactory(make: String, model: String): ViewModelProvider.Factory
    fun binViewModelFactory(): ViewModelProvider.Factory
    fun peopleViewModelFactory(): ViewModelProvider.Factory
    fun personDetailViewModelFactory(personId: String): ViewModelProvider.Factory
    fun exploreViewModelFactory(): ViewModelProvider.Factory
    fun locationDetailViewModelFactory(locationKey: String): ViewModelProvider.Factory
    fun searchViewModelFactory(initialSimilarIds: List<String> = emptyList()): ViewModelProvider.Factory
    fun mapViewModelFactory(
        focusLat: Double? = null,
        focusLon: Double? = null,
        focusBounds: MapBounds? = null,
    ): ViewModelProvider.Factory
    fun backupSettingsViewModelFactory(): ViewModelProvider.Factory
    fun backupDeviceFoldersViewModelFactory(): ViewModelProvider.Factory
    fun uploadActivityViewModelFactory(): ViewModelProvider.Factory
    fun freeUpSpaceViewModelFactory(): ViewModelProvider.Factory
    fun mediaViewerViewModelFactory(
        initialMediaId: String,
        source: ViewerSource = ViewerSource.Timeline,
        projectionSourceOverride: TimelineProjectionSource? = null,
        allowJumpToTimeline: Boolean = source != ViewerSource.Timeline && source != ViewerSource.Bin,
    ): ViewModelProvider.Factory

    /**
     * Warms up the persisted session, Room database, connectivity monitor, networking stack, and
     * image loader off the main thread at process start so Frame 1 doesn't stall on initialization
     * or DataStore I/O.
     */
    fun warmUp()
}

class DefaultAppContainer(private val context: Context) : AppContainer {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val albumFlushMutex = Mutex()

    override val dispatchers: AppDispatchers by lazy {
        DefaultAppDispatchers()
    }

    private val network: NetworkModule by lazy {
        NetworkModule(
            context = context,
            applicationScope = applicationScope,
            dispatchers = dispatchers,
            onClearSessionData = ::clearSessionData,
        )
    }

    private val storage: StorageModule by lazy {
        StorageModule(
            context = context,
            network = network,
            dispatchers = dispatchers,
            applicationScope = applicationScope,
        )
    }

    override val database: AppDatabase get() = storage.database
    override val mediaDao: MediaDao get() = storage.mediaDao
    override val deviceFolderDao: DeviceFolderDao get() = storage.deviceFolderDao
    override val uploadQueueDao: UploadQueueDao get() = storage.uploadQueueDao
    override val uploadHistoryDao: UploadHistoryDao get() = storage.uploadHistoryDao
    override val albumDao: AlbumDao get() = storage.albumDao
    override val pendingAlbumAdditionDao: PendingAlbumAdditionDao
        get() = storage.pendingAlbumAdditionDao
    override val dailyCardDao: DailyCardDao get() = storage.dailyCardDao
    override val sessionManager: SessionManager get() = network.sessionManager
    override val cookieJar: PersistentCookieJar get() = network.cookieJar
    override val okHttpClient: OkHttpClient get() = network.okHttpClient
    override val photosApiService: PhotosApiService get() = network.photosApiService
    override val networkMonitor: NetworkMonitor get() = network.networkMonitor
    override val lanServerScanner: LanServerScanner get() = network.lanServerScanner
    override val localMediaStore: LocalMediaStore get() = storage.localMediaStore
    override val imageLoader: ImageLoader get() = storage.imageLoader
    override val memoryCacheKeyRegistry: MemoryCacheKeyRegistry get() = storage.memoryCacheKeyRegistry
    override val mediaImageRevisions: MediaImageRevisions get() = storage.mediaImageRevisions
    override val mediaWriteConsent: MediaWriteConsent get() = storage.mediaWriteConsent
    override val mediaDeleteConsent: MediaDeleteConsent get() = storage.mediaDeleteConsent
    override val fullResFileCache: FullResFileStore get() = storage.fullResFileCache
    override val shareCache: ShareCache get() = storage.shareCache
    override val motionPhotoCache: MotionPhotoCacheStore get() = storage.motionPhotoCache
    override val localMotionPhotoReader: LocalMotionPhotoReaderSource get() = storage.localMotionPhotoReader
    override val localMediaInfoReader: LocalMediaInfoSource get() = storage.localMediaInfoReader
    override val videoPreferencesStore: VideoPreferencesSource get() = storage.videoPreferencesStore
    override val gridScalePreferencesSource: GridScalePreferencesSource
        get() = storage.gridScalePreferencesSource
    override val searchPreferencesSource: SearchPreferencesSource
        get() = storage.searchPreferencesSource
    override val mapPreferencesSource: MapPreferencesSource
        get() = storage.mapPreferencesSource
    override val collectionViewModePreferencesSource: CollectionViewModePreferencesSource
        get() = storage.collectionViewModePreferencesSource
    override val backupPreferencesStore: BackupPreferencesSource get() = storage.backupPreferencesStore
    override val blake3Hasher: Blake3Hasher get() = storage.blake3Hasher
    override val uploadFiles: MediaStoreUploadFiles get() = storage.uploadFiles

    private val currentUserIdFlow: StateFlow<Int?> by lazy {
        sessionManager.authState
            .map { (it as? AuthState.Authenticated)?.user?.id }
            .stateIn(
                scope = applicationScope,
                started = SharingStarted.Eagerly,
                initialValue = (sessionManager.authState.value as? AuthState.Authenticated)?.user?.id,
            )
    }

    override val pendingAlbumStore: PendingAlbumStore by lazy {
        RoomPendingAlbumStore(pendingAlbumAdditionDao)
    }

    override val albumRepository: AlbumRepository by lazy {
        AlbumRepositoryImpl(
            albumDao = albumDao,
            pendingAlbumStore = pendingAlbumStore,
            mediaRepository = mediaRepository,
            apiService = photosApiService,
            enqueueBackupUseCase = enqueueBackupUseCase,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            dispatchers = dispatchers,
            currentUserIdProvider = {
                (sessionManager.authState.value as? AuthState.Authenticated)?.user?.id
            },
            flushMutex = albumFlushMutex,
        )
    }

    private val pendingAlbumFlusherLazy = lazy {
        PendingAlbumFlusher(
            pendingAlbumStore = pendingAlbumStore,
            apiService = photosApiService,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            isSessionActive = { sessionManager.isSessionActive },
            isOnline = { networkMonitor.isOnline.value },
            appScope = applicationScope,
            dispatchers = dispatchers,
            flushMutex = albumFlushMutex,
            onAlbumFlushed = { albumId -> albumRepository.refreshAlbum(albumId) },
        )
    }
    override val pendingAlbumFlusher: PendingAlbumFlusher by pendingAlbumFlusherLazy

    private val uploadTicketProviderLazy = lazy {
        UploadTicketProvider(apiService = photosApiService, dispatchers = dispatchers)
    }
    private val uploadTicketProvider: UploadTicketProvider by uploadTicketProviderLazy

    override val tusUploadClient: TusUploadClient by lazy {
        TusUploadClient(
            client = network.uploadOkHttpClient,
            serverUrlProvider = sessionManager::getServerUrl,
            ticketProvider = uploadTicketProvider,
        )
    }

    override val backupWorkScheduler: BackupWorkScheduler by lazy {
        WorkManagerBackupScheduler(
            context = context,
            isSessionActive = { sessionManager.isSessionActive },
        )
    }

    override val enqueueBackupUseCase: EnqueueBackupUseCase by lazy {
        EnqueueBackupUseCase(
            mediaRepository = mediaRepository,
            uploadQueueStore = uploadQueueStore,
            backupPreferencesSource = backupPreferencesStore,
            backupWorkScheduler = backupWorkScheduler,
        )
    }

    override val deleteMediaUseCase: DeleteMediaUseCase by lazy {
        DeleteMediaUseCase(
            mediaRepository = mediaRepository,
            mediaMutationRepository = mediaMutationRepository,
            uploadQueueStore = uploadQueueStore,
            deviceMediaDeleter = mediaDeleteConsent,
            mediaDetailsRepository = mediaDetailsRepository,
            fullResFileCache = fullResFileCache,
            shareCache = shareCache,
            memoryCacheKeyRegistry = memoryCacheKeyRegistry,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            dispatchers = dispatchers,
            isOnline = { networkMonitor.isOnline.value },
            appScope = applicationScope,
            pendingAlbumStore = pendingAlbumStore,
            albumRepository = albumRepository,
        )
    }

    override val freeUpSpaceUseCase: FreeUpSpaceUseCase by lazy {
        FreeUpSpaceUseCase(
            mediaRepository = mediaRepository,
            uploadQueueStore = uploadQueueStore,
            localMediaStore = localMediaStore,
            mediaAccess = { MediaPermissions.read(context) },
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            deleteMediaUseCase = deleteMediaUseCase,
            dispatchers = dispatchers,
        )
    }

    private val mediaSelectionUseCase: MediaSelectionUseCase by lazy {
        MediaSelectionUseCase(
            mediaRepository = mediaRepository,
            mediaDetailsRepository = mediaDetailsRepository,
            mediaFileSharer = mediaFileSharer,
            enqueueBackupUseCase = enqueueBackupUseCase,
            deleteMediaUseCase = deleteMediaUseCase,
            dispatchers = dispatchers,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
        )
    }

    private val uploadQueueRunnerLazy = lazy {
        UploadQueueRunner(
            isAuthenticated = { sessionManager.isSessionActive },
            mediaRepository = mediaRepository,
            deviceFolderRepository = deviceFolderRepository,
            uploadQueueStore = uploadQueueStore,
            backupPreferencesSource = backupPreferencesStore,
            constraintChecker = AndroidBackupConstraintChecker(context),
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            blake3Hasher = blake3Hasher,
            apiService = photosApiService,
            passTwoReconciler = passTwoReconciler,
            uploadFileResolver = uploadFiles,
            tusUploader = tusUploadClient,
            dispatchers = dispatchers,
            uploadHistoryStore = uploadHistoryStore,
            pendingAlbumFlusher = pendingAlbumFlusher,
        )
    }
    override val uploadQueueRunner: UploadQueueRunner by uploadQueueRunnerLazy

    override val workerFactory: WorkerFactory by lazy {
        PhotosWorkerFactory(this)
    }

    private val passTwoReconciler: PassTwoReconciler by lazy {
        PassTwoReconciler(
            mediaRepository = mediaRepository,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            pendingAlbumStore = pendingAlbumStore,
        )
    }

    override val uploadQueueStore: UploadQueueStore by lazy {
        UploadQueueRepositoryImpl(uploadQueueDao = uploadQueueDao, dispatchers = dispatchers)
    }

    override val uploadHistoryStore: UploadHistoryStore by lazy {
        UploadHistoryRepositoryImpl(
            database = database,
            uploadHistoryDao = uploadHistoryDao,
            dispatchers = dispatchers,
        )
    }

    override val authRepository: AuthRepository by lazy {
        AuthRepositoryImpl(
            apiService = photosApiService,
            sessionManager = sessionManager,
            cookieJar = cookieJar,
            directClient = network.directClient,
            lanServerScanner = lazy { lanServerScanner },
            dispatchers = dispatchers,
            applicationScope = applicationScope,
        )
    }

    override val mediaRepository: MediaRepository by lazy {
        MediaRepositoryImpl(
            database = database,
            mediaDao = mediaDao,
            dispatchers = dispatchers,
        )
    }

    override val deviceFolderRepository: DeviceFolderRepository by lazy {
        DeviceFolderRepositoryImpl(
            database = database,
            deviceFolderDao = deviceFolderDao,
            uploadQueueDao = uploadQueueDao,
        )
    }

    override val mediaDetailsRepository: MediaDetailsRepository by lazy {
        MediaDetailsRepositoryImpl(
            apiService = photosApiService,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }

    private val peopleRepositoryLazy = lazy {
        PeopleRepositoryImpl(
            apiService = photosApiService,
            mediaDetailsRepository = mediaDetailsRepository,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }
    override val peopleRepository: PeopleRepository by peopleRepositoryLazy

    override val mediaFileSharer: MediaFileSharer by lazy {
        DefaultMediaFileSharer(
            context = context,
            shareCache = shareCache,
            fullResFileCache = fullResFileCache,
            okHttpClient = okHttpClient,
            sessionManager = sessionManager,
            dispatchers = dispatchers,
            imageLoader = imageLoader,
        )
    }

    private val mediaMutationRepository: MediaMutationRepository by lazy {
        MediaMutationRepositoryImpl(apiService = photosApiService)
    }

    private val rotateMediaUseCase: RotateMediaUseCase by lazy {
        RotateMediaUseCase(
            mediaRepository = mediaRepository,
            mediaMutationRepository = mediaMutationRepository,
            localFileOverwriteHelper = storage.localFileOverwriteHelper,
            fullResFileCache = fullResFileCache,
            shareCache = shareCache,
            albumRepository = albumRepository,
            pendingAlbumStore = pendingAlbumStore,
        )
    }

    private val editMediaDateTimeUseCase: EditMediaDateTimeUseCase by lazy {
        EditMediaDateTimeUseCase(
            mediaRepository = mediaRepository,
            mediaMutationRepository = mediaMutationRepository,
            localFileOverwriteHelper = storage.localFileOverwriteHelper,
            fullResFileCache = fullResFileCache,
            shareCache = shareCache,
            mediaDetailsRepository = mediaDetailsRepository,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
        )
    }

    private val editMediaLocationUseCase: EditMediaLocationUseCase by lazy {
        EditMediaLocationUseCase(
            mediaRepository = mediaRepository,
            mediaMutationRepository = mediaMutationRepository,
            localFileOverwriteHelper = storage.localFileOverwriteHelper,
            fullResFileCache = fullResFileCache,
            shareCache = shareCache,
            mediaDetailsRepository = mediaDetailsRepository,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
        )
    }

    override val mediaRefreshCoordinator: MediaRefreshCoordinator by lazy {
        DefaultMediaRefreshCoordinator(
            mediaDetailsRepository = mediaDetailsRepository,
            fullResFileCache = fullResFileCache,
            scope = applicationScope,
            syncRunner = { syncTimelineUseCase() },
        )
    }

    override val scanLocalMediaUseCase: ScanLocalMediaUseCase by lazy {
        ScanLocalMediaUseCase(
            localMediaStore = localMediaStore,
            mediaRepository = mediaRepository,
            deviceFolderRepository = deviceFolderRepository,
            scanStateStore = sessionManager,
            dispatchers = dispatchers,
            uploadQueueStore = uploadQueueStore,
            pendingAlbumStore = pendingAlbumStore,
            backUpAllNewFolders = { backupPreferencesStore.current().backUpAllFolders },
        )
    }

    override val syncTimelineUseCase: SyncTimelineUseCase by lazy {
        SyncTimelineUseCase(
            apiService = photosApiService,
            mediaRepository = mediaRepository,
            sessionManager = sessionManager,
            dispatchers = dispatchers,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            uploadQueueStore = uploadQueueStore,
            passTwoReconciler = passTwoReconciler,
            uploadHistoryStore = uploadHistoryStore,
            albumRepository = albumRepository,
            pendingAlbumFlusher = pendingAlbumFlusher,
        )
    }

    override val observeTimelineUseCase: ObserveTimelineUseCase by lazy {
        ObserveTimelineUseCase(
            mediaRepository = mediaRepository,
            dispatchers = dispatchers,
            timelineProjectionStore = timelineProjectionStore,
        )
    }

    override val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase by lazy {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        CalculateTimelineLayoutUseCase(
            maxThumbnailHeightPx = if (activityManager?.isLowRamDevice == true) 480 else 720,
        )
    }

    override val timelineProjectionStore: TimelineProjectionStore by lazy {
        TimelineProjectionStore(
            mediaRepository = mediaRepository,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }

    override val remoteMediaHydrator: RemoteMediaHydrator by lazy {
        RemoteMediaHydrator(
            mediaRepository = mediaRepository,
            dispatchers = dispatchers,
        )
    }

    private val cameraRepositoryLazy = lazy {
        CameraRepositoryImpl(
            apiService = photosApiService,
            mediaRepository = mediaRepository,
            hydrator = remoteMediaHydrator,
            dispatchers = dispatchers,
        )
    }
    override val cameraRepository: CameraRepository by cameraRepositoryLazy

    private val binRepositoryLazy = lazy {
        BinRepositoryImpl(
            apiService = photosApiService,
            mediaMutationRepository = mediaMutationRepository,
            mediaRepository = mediaRepository,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            mediaDetailsRepository = mediaDetailsRepository,
            fullResFileCache = fullResFileCache,
            shareCache = shareCache,
            uploadQueueStore = uploadQueueStore,
            passTwoReconciler = passTwoReconciler,
            albumRepository = albumRepository,
            dispatchers = dispatchers,
            appScope = applicationScope,
            memoryCacheKeyRegistry = memoryCacheKeyRegistry,
        )
    }
    override val binRepository: BinRepository by binRepositoryLazy

    private val searchRepositoryLazy = lazy {
        SearchRepositoryImpl(
            apiService = photosApiService,
            searchPreferencesSource = searchPreferencesSource,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            isOnline = { networkMonitor.isOnline.value },
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }
    override val searchRepository: SearchRepository by searchRepositoryLazy

    private val mapRepositoryLazy = lazy {
        MapRepositoryImpl(
            apiService = photosApiService,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }
    override val mapRepository: MapRepository by mapRepositoryLazy

    private val exploreRepositoryLazy = lazy {
        ExploreRepositoryImpl(
            apiService = photosApiService,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }
    override val exploreRepository: ExploreRepository by exploreRepositoryLazy

    private val dailyCardRepositoryLazy = lazy {
        DailyCardRepositoryImpl(
            dailyCardDao = dailyCardDao,
            mediaRepository = mediaRepository,
            apiService = photosApiService,
            mediaRefreshCoordinator = mediaRefreshCoordinator,
            isOnline = { networkMonitor.isOnline.value },
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }
    override val dailyCardRepository: DailyCardRepository by dailyCardRepositoryLazy

    override val bootstrapState: BootstrapState by lazy {
        // Reached only after `SessionManager` loaded its persisted state, since that gates auth.
        BootstrapState(
            needsBootstrap = sessionManager.latestSyncTimestamp.value <= 0L &&
                !sessionManager.hasScanSignature.value,
        )
    }

    private suspend fun clearSessionData() {
        bootstrapState.reset()
        mediaWriteConsent.onResult(false)
        mediaDeleteConsent.onResult(false)
        mediaImageRevisions.clear()
        mediaRefreshCoordinator.clearSessionState()
        if (cameraRepositoryLazy.isInitialized()) {
            cameraRepository.clearSessionState()
        }
        if (binRepositoryLazy.isInitialized()) {
            binRepository.clearSessionState()
        }
        if (searchRepositoryLazy.isInitialized()) {
            searchRepository.clearInMemoryState()
        }
        if (mapRepositoryLazy.isInitialized()) {
            mapRepository.clearInMemoryState()
        }
        if (exploreRepositoryLazy.isInitialized()) {
            exploreRepository.clearInMemoryState()
        }
        if (dailyCardRepositoryLazy.isInitialized()) {
            dailyCardRepository.clearInMemoryState()
        }
        if (uploadTicketProviderLazy.isInitialized()) {
            uploadTicketProvider.invalidate()
        }
        timelineProjectionStore.stop()
        withContext(dispatchers.io) {
            backupWorkScheduler.cancelAllWork()
            if (uploadQueueRunnerLazy.isInitialized()) {
                // Wait for any cancelled worker's NonCancellable cleanup before clearing Room.
                uploadQueueRunner.awaitIdle()
            }
            if (pendingAlbumFlusherLazy.isInitialized()) {
                pendingAlbumFlusher.awaitIdle()
            }
            albumRepository.clearAll()
            mediaRepository.clearAll()
            dailyCardDao.clearAll()
            uploadQueueStore.clearAll()
            uploadHistoryStore.clearAll()
            imageLoader.memoryCache?.clear()
            imageLoader.diskCache?.clear()
            memoryCacheKeyRegistry.clear()
            mediaDetailsRepository.clear()
            if (peopleRepositoryLazy.isInitialized()) {
                peopleRepository.clearAll()
            }
            searchPreferencesSource.clearAll()
            mapPreferencesSource.clearAll()
            fullResFileCache.clear()
            shareCache.clear()
            motionPhotoCache.clear()
            MiniMapSnapshotRenderer.clear()
        }
        timelineProjectionStore.reset()
    }

    override fun warmUp() {
        applicationScope.launch(dispatchers.io) {
            // Start loading persisted auth state off the main thread so Frame 1 can skip Loading.
            sessionManager
            // Warm up connectivity, HTTP, and Coil off the main thread before AuthenticatedSession.
            networkMonitor
            okHttpClient
            photosApiService
            imageLoader
            // Coil 3's DiskLruCache reads its 1 GB journal lazily on first openSnapshot/openEditor;
            // force that here so the first cloud image on Collections doesn't stall behind it.
            runCatching { imageLoader.diskCache?.openSnapshot(DISK_CACHE_WARMUP_KEY)?.close() }
        }
        applicationScope.launch(dispatchers.io) {
            // Opening a connection is what actually opens SQLite; the builder alone is lazy.
            database.useWriterConnection { }
        }
    }

    override fun authViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer { AuthViewModel(authRepository = authRepository) }
    }

    override fun onboardingViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            OnboardingViewModel(
                backupPreferencesSource = backupPreferencesStore,
                enqueueBackupUseCase = enqueueBackupUseCase,
            )
        }
    }

    override fun mainViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            MainViewModel(
                authRepository = authRepository,
                syncTimelineUseCase = syncTimelineUseCase,
                scanLocalMediaUseCase = scanLocalMediaUseCase,
                localMediaStore = localMediaStore,
                enqueueBackupUseCase = enqueueBackupUseCase,
                backupWorkScheduler = backupWorkScheduler,
                bootstrapState = bootstrapState,
                networkMonitor = networkMonitor,
                uploadQueueStore = uploadQueueStore,
                pendingAlbumFlusher = pendingAlbumFlusher,
            )
        }
    }

    override fun timelineViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            TimelineViewModel(
                observeTimelineUseCase = observeTimelineUseCase,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                dispatchers = dispatchers,
                isBootstrapping = bootstrapState.isBootstrapping,
                uploadQueueStore = uploadQueueStore,
                imageRevisions = mediaImageRevisions.revisions,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                selectionUseCase = mediaSelectionUseCase,
                gridScalePreferencesSource = gridScalePreferencesSource,
                dailyCardRepository = dailyCardRepository,
            )
        }
    }

    override fun deviceFoldersViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            DeviceFoldersViewModel(
                deviceFolderRepository = deviceFolderRepository,
                backupPreferencesSource = backupPreferencesStore,
                collectionViewModePreferencesSource = collectionViewModePreferencesSource,
            )
        }
    }

    override fun deviceFolderDetailViewModelFactory(bucketId: String): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            DeviceFolderDetailViewModel(
                bucketId = bucketId,
                mediaRepository = mediaRepository,
                deviceFolderRepository = deviceFolderRepository,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                imageRevisions = mediaImageRevisions.revisions,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                backupPreferencesSource = backupPreferencesStore,
                enqueueBackupUseCase = enqueueBackupUseCase,
                selectionUseCase = mediaSelectionUseCase,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun albumsViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            AlbumsViewModel(
                albumRepository = albumRepository,
                serverUrlFlow = authRepository.serverUrl,
                isOnlineFlow = networkMonitor.isOnline,
                currentUserIdFlow = currentUserIdFlow,
                collectionViewModePreferencesSource = collectionViewModePreferencesSource,
            )
        }
    }

    override fun albumDetailViewModelFactory(
        albumId: String,
        startEditingTitle: Boolean,
    ): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            AlbumDetailViewModel(
                albumId = albumId,
                albumRepository = albumRepository,
                timelineProjectionStore = timelineProjectionStore,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                currentUserIdFlow = currentUserIdFlow,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                startEditingTitle = startEditingTitle,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun albumPickerViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            AlbumPickerViewModel(
                albumRepository = albumRepository,
                serverUrlFlow = authRepository.serverUrl,
                isOnlineFlow = networkMonitor.isOnline,
                currentUserIdFlow = currentUserIdFlow,
            )
        }
    }

    override fun camerasViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            CamerasViewModel(
                cameraRepository = cameraRepository,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                collectionViewModePreferencesSource = collectionViewModePreferencesSource,
            )
        }
    }

    override fun cameraDetailViewModelFactory(
        make: String,
        model: String,
    ): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            CameraDetailViewModel(
                make = make,
                model = model,
                cameraRepository = cameraRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun binViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            BinViewModel(
                binRepository = binRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                dispatchers = dispatchers,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun peopleViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            PeopleViewModel(
                peopleRepository = peopleRepository,
                dispatchers = dispatchers,
            )
        }
    }

    override fun personDetailViewModelFactory(personId: String): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            PersonDetailViewModel(
                personId = personId,
                peopleRepository = peopleRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun exploreViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            ExploreViewModel(
                exploreRepository = exploreRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                dispatchers = dispatchers,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
            )
        }
    }

    override fun locationDetailViewModelFactory(locationKey: String): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            LocationDetailViewModel(
                locationKey = locationKey,
                exploreRepository = exploreRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                gridScalePreferencesSource = gridScalePreferencesSource,
                mapPreferencesSource = mapPreferencesSource,
            )
        }
    }

    override fun searchViewModelFactory(initialSimilarIds: List<String>): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            SearchViewModel(
                searchRepository = searchRepository,
                searchPreferencesSource = searchPreferencesSource,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                peopleRepository = peopleRepository,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialSimilarIds = initialSimilarIds,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
                gridScalePreferencesSource = gridScalePreferencesSource,
            )
        }
    }

    override fun mapViewModelFactory(
        focusLat: Double?,
        focusLon: Double?,
        focusBounds: MapBounds?,
    ): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val metrics = context.resources.displayMetrics
            MapViewModel(
                focusLat = focusLat,
                focusLon = focusLon,
                focusBounds = focusBounds,
                mapRepository = mapRepository,
                mediaRepository = mediaRepository,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                remoteMediaHydrator = remoteMediaHydrator,
                calculateTimelineLayoutUseCase = calculateTimelineLayoutUseCase,
                uploadQueueStore = uploadQueueStore,
                dispatchers = dispatchers,
                mapPreferencesSource = mapPreferencesSource,
                gridScalePreferencesSource = gridScalePreferencesSource,
                selectionUseCase = mediaSelectionUseCase,
                imageRevisions = mediaImageRevisions.revisions,
                isOnlineFlow = networkMonitor.isOnline,
                serverUrlFlow = authRepository.serverUrl,
                initialWidthPx = metrics.widthPixels,
                initialDensity = metrics.density,
            )
        }
    }

    override fun backupSettingsViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            BackupSettingsViewModel(
                authRepository = authRepository,
                backupPreferencesSource = backupPreferencesStore,
                deviceFolderRepository = deviceFolderRepository,
                uploadQueueStore = uploadQueueStore,
                enqueueBackupUseCase = enqueueBackupUseCase,
                uploadHistoryStore = uploadHistoryStore,
            )
        }
    }

    override fun backupDeviceFoldersViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            BackupDeviceFoldersViewModel(
                authRepository = authRepository,
                backupPreferencesSource = backupPreferencesStore,
                deviceFolderRepository = deviceFolderRepository,
                enqueueBackupUseCase = enqueueBackupUseCase,
            )
        }
    }

    override fun uploadActivityViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            UploadActivityViewModel(
                authRepository = authRepository,
                uploadQueueStore = uploadQueueStore,
                uploadHistoryStore = uploadHistoryStore,
                localMediaInfoSource = localMediaInfoReader,
                enqueueBackupUseCase = enqueueBackupUseCase,
                dispatchers = dispatchers,
            )
        }
    }

    override fun freeUpSpaceViewModelFactory(): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            FreeUpSpaceViewModel(freeUpSpaceUseCase = freeUpSpaceUseCase)
        }
    }

    override fun mediaViewerViewModelFactory(
        initialMediaId: String,
        source: ViewerSource,
        projectionSourceOverride: TimelineProjectionSource?,
        allowJumpToTimeline: Boolean,
    ): ViewModelProvider.Factory = viewModelFactory {
        val effectiveAllowJump =
            allowJumpToTimeline && source != ViewerSource.Timeline && source != ViewerSource.Bin
        val isBinMode = source == ViewerSource.Bin
        val sourceAlbumId = (source as? ViewerSource.Album)?.albumId
        val sourcePersonId = (source as? ViewerSource.Person)?.personId
        initializer {
            MediaViewerViewModel(
                initialMediaId = initialMediaId,
                timelineProjectionStore = projectionSourceOverride ?: projectionSourceFor(source),
                mediaRepository = mediaRepository,
                mediaDetailsRepository = mediaDetailsRepository,
                fullResFileCache = fullResFileCache,
                localMediaInfoReader = localMediaInfoReader,
                localMotionPhotoReader = localMotionPhotoReader,
                motionPhotoCache = motionPhotoCache,
                mediaFileSharer = mediaFileSharer,
                dispatchers = dispatchers,
                videoPreferencesStore = videoPreferencesStore,
                isUnmeteredWithoutDataSaverProvider = networkMonitor::isUnmeteredWithoutDataSaver,
                mediaRefreshCoordinator = mediaRefreshCoordinator,
                mediaMutationRepository = mediaMutationRepository,
                rotateMediaUseCase = rotateMediaUseCase,
                editMediaDateTimeUseCase = editMediaDateTimeUseCase,
                editMediaLocationUseCase = editMediaLocationUseCase,
                hasLocationPermissionProvider = { MediaPermissions.hasLocationAccess(context) },
                mediaWriteConsent = mediaWriteConsent,
                imageCacheEvictor = storage.imageCacheEvictor,
                mediaImageRevisions = mediaImageRevisions,
                uploadQueueStore = uploadQueueStore,
                enqueueBackupUseCase = enqueueBackupUseCase,
                deleteMediaUseCase = deleteMediaUseCase,
                isOnlineProvider = { networkMonitor.isOnline.value },
                appScope = applicationScope,
                mainTimelineProjectionSource = timelineProjectionStore.takeIf { effectiveAllowJump },
                allowJumpToTimeline = effectiveAllowJump,
                binRepository = binRepository.takeIf { isBinMode },
                isBinMode = isBinMode,
                sourceAlbumId = sourceAlbumId,
                sourcePersonId = sourcePersonId,
            )
        }
    }

    /** The timeline store is shared app-wide; folder and album sources are subscription-scoped. */
    private fun projectionSourceFor(source: ViewerSource): TimelineProjectionSource = when (source) {
        ViewerSource.Timeline -> timelineProjectionStore

        is ViewerSource.DeviceFolder -> DeviceFolderProjectionSource(
            bucketId = source.bucketId,
            mediaRepository = mediaRepository,
            scope = applicationScope,
            dispatchers = dispatchers,
        )

        is ViewerSource.Album -> AlbumProjectionSource(
            albumId = source.albumId,
            albumRepository = albumRepository,
            scope = applicationScope,
            dispatchers = dispatchers,
        )

        is ViewerSource.Person -> PersonProjectionSource(
            personId = source.personId,
            peopleRepository = peopleRepository,
            hydrator = remoteMediaHydrator,
            scope = applicationScope,
            dispatchers = dispatchers,
        )

        is ViewerSource.Camera,
        ViewerSource.Bin,
        is ViewerSource.Location,
        ViewerSource.Search,
        ViewerSource.Map,
        ViewerSource.Explore,
        -> EmptyTimelineProjectionSource
    }

    private object EmptyTimelineProjectionSource : TimelineProjectionSource {
        override val state: StateFlow<TimelineProjectionState> =
            MutableStateFlow(TimelineProjectionState.Loaded(persistentListOf()))
    }

    private companion object {
        const val DISK_CACHE_WARMUP_KEY = "__disk_cache_warmup__"
    }
}
