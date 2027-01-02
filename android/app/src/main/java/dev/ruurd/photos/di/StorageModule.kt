package dev.ruurd.photos.di

import android.content.Context
import coil3.ImageLoader
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.Blake3Hasher
import dev.ruurd.photos.core.common.ContentResolverBlake3Hasher
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.AlbumDao
import dev.ruurd.photos.core.database.dao.DailyCardDao
import dev.ruurd.photos.core.database.dao.DeviceFolderDao
import dev.ruurd.photos.core.database.dao.MediaDao
import dev.ruurd.photos.core.database.dao.PendingAlbumAdditionDao
import dev.ruurd.photos.core.database.dao.UploadHistoryDao
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.image.FullResFileCache
import dev.ruurd.photos.core.image.MediaImageCacheEvictor
import dev.ruurd.photos.core.image.MediaImageRevisions
import dev.ruurd.photos.core.image.MemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.PhotosImageLoader
import dev.ruurd.photos.core.image.ShareCache
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.BackupPreferencesStore
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewModePreferencesStore
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.GridScalePreferencesStore
import dev.ruurd.photos.core.network.MapPreferencesSource
import dev.ruurd.photos.core.network.MapPreferencesStore
import dev.ruurd.photos.core.network.SearchPreferencesSource
import dev.ruurd.photos.core.network.SearchPreferencesStore
import dev.ruurd.photos.core.network.VideoPreferencesSource
import dev.ruurd.photos.core.network.VideoPreferencesStore
import dev.ruurd.photos.core.permissions.MediaDeleteConsent
import dev.ruurd.photos.core.permissions.MediaWriteConsent
import dev.ruurd.photos.data.datasource.local.LocalFileOverwriteHelper
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoReader
import dev.ruurd.photos.data.datasource.local.MediaStoreDataSource
import dev.ruurd.photos.data.datasource.local.MediaStoreFileOverwriteHelper
import dev.ruurd.photos.data.datasource.local.MediaStoreUploadFiles
import dev.ruurd.photos.domain.repository.LocalMediaStore
import dev.ruurd.photos.features.viewer.components.LocalMotionPhotoReader
import dev.ruurd.photos.features.viewer.components.MotionPhotoCache
import kotlinx.coroutines.CoroutineScope

internal class StorageModule(
    context: Context,
    network: NetworkModule,
    dispatchers: AppDispatchers,
    applicationScope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    val database: AppDatabase by lazy {
        AppDatabase.create(appContext)
    }

    val mediaDao: MediaDao by lazy {
        database.mediaDao()
    }

    val deviceFolderDao: DeviceFolderDao by lazy {
        database.deviceFolderDao()
    }

    val uploadQueueDao: UploadQueueDao by lazy {
        database.uploadQueueDao()
    }

    val uploadHistoryDao: UploadHistoryDao by lazy {
        database.uploadHistoryDao()
    }

    val albumDao: AlbumDao by lazy {
        database.albumDao()
    }

    val pendingAlbumAdditionDao: PendingAlbumAdditionDao by lazy {
        database.pendingAlbumAdditionDao()
    }

    val dailyCardDao: DailyCardDao by lazy {
        database.dailyCardDao()
    }

    val localMediaStore: LocalMediaStore by lazy {
        MediaStoreDataSource(appContext)
    }

    val uploadFiles: MediaStoreUploadFiles by lazy {
        MediaStoreUploadFiles(appContext)
    }

    val fullResFileCache: FullResFileCache by lazy {
        FullResFileCache(
            context = appContext,
            okHttpClient = network.okHttpClient,
            sessionManager = network.sessionManager,
            scope = applicationScope,
            dispatchers = dispatchers,
        )
    }

    val shareCache: ShareCache by lazy {
        ShareCache(context = appContext, dispatchers = dispatchers)
    }

    val localMediaInfoReader: LocalMediaInfoReader by lazy {
        LocalMediaInfoReader(context = appContext, dispatchers = dispatchers)
    }

    val localMotionPhotoReader: LocalMotionPhotoReader by lazy {
        LocalMotionPhotoReader(appContext = appContext, dispatchers = dispatchers)
    }

    val motionPhotoCache: MotionPhotoCache by lazy {
        MotionPhotoCache(context = appContext, scope = applicationScope, dispatchers = dispatchers)
    }

    val videoPreferencesStore: VideoPreferencesSource by lazy {
        VideoPreferencesStore(context = appContext, scope = applicationScope)
    }

    val backupPreferencesStore: BackupPreferencesSource by lazy {
        BackupPreferencesStore(context = appContext, scope = applicationScope)
    }

    val gridScalePreferencesSource: GridScalePreferencesSource by lazy {
        GridScalePreferencesStore(context = appContext, scope = applicationScope)
    }

    val searchPreferencesSource: SearchPreferencesSource by lazy {
        SearchPreferencesStore(context = appContext, scope = applicationScope)
    }

    val collectionViewModePreferencesSource: CollectionViewModePreferencesSource by lazy {
        CollectionViewModePreferencesStore(context = appContext, scope = applicationScope)
    }

    val mapPreferencesSource: MapPreferencesSource by lazy {
        MapPreferencesStore(context = appContext, scope = applicationScope)
    }

    val blake3Hasher: Blake3Hasher by lazy {
        ContentResolverBlake3Hasher(context = appContext, dispatchers = dispatchers)
    }

    val localFileOverwriteHelper: LocalFileOverwriteHelper by lazy {
        MediaStoreFileOverwriteHelper(
            context = appContext,
            fullResFileCache = fullResFileCache,
            dispatchers = dispatchers,
        )
    }

    val mediaWriteConsent: MediaWriteConsent by lazy {
        MediaWriteConsent(appContext)
    }

    val mediaDeleteConsent: MediaDeleteConsent by lazy {
        MediaDeleteConsent(context = appContext, dispatchers = dispatchers)
    }

    val mediaImageRevisions: MediaImageRevisions by lazy {
        MediaImageRevisions()
    }

    val memoryCacheKeyRegistry: MemoryCacheKeyRegistry by lazy {
        MemoryCacheKeyRegistry()
    }

    val imageLoader: ImageLoader by lazy {
        PhotosImageLoader.create(appContext, network.okHttpClient)
    }

    val imageCacheEvictor: MediaImageCacheEvictor by lazy {
        MediaImageCacheEvictor(
            imageLoader = imageLoader,
            baseUrlProvider = network.sessionManager::getServerUrl,
            dispatchers = dispatchers,
            memoryCacheKeyRegistry = memoryCacheKeyRegistry,
            imageRevisions = mediaImageRevisions,
        )
    }
}
