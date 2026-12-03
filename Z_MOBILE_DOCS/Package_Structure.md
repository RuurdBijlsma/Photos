### Part 3: Recommended Package Structure

```text
app/src/main/java/dev/ruurd/photos/
├── core/
│   ├── common/             # AppDispatchers, Blake3Hasher, MediaRefreshCoordinator, MediaFileSharer, SingleFlightGroup
│   ├── database/           # Room Database (AppDatabase + MIGRATION_2_3..4_5), TypeConverters
│   │   ├── dao/            # MediaDao, DeviceFolderDao, UploadQueueDao, UploadHistoryDao, AlbumDao
│   │   └── entity/         # MediaEntity, DeviceFolderEntity, UploadQueueEntity, UploadHistoryEntity, UploadStatus, SyncStatus, TimelineMediaProjection, AlbumEntity
│   ├── network/            # OkHttp, Retrofit (Protobuf Lite + kotlinx.serialization), CookieJar, SessionManager, NetworkMonitor, BackupPreferencesStore, VideoPreferencesStore
│   │   ├── api/            # PhotosApiService
│   │   ├── auth/           # AuthAuthenticator
│   │   ├── cookie/         # PersistentCookieJar implementation
│   │   ├── discovery/      # LanServerScanner
│   │   ├── dto/            # JSON DTOs (AuthDtos, MediaItemDtos incl. PatchField, UploadDtos, TrashDtos)
│   │   ├── interceptor/    # DynamicBaseUrlInterceptor
│   │   └── tus/            # TusUploadClient (resumable TUS 1.0.0 client)
│   ├── image/              # Coil ImageLoader, LibavifDecoder, MediaStoreThumbnailFetcher, MemoryCacheKeyRegistry, MediaImageRevisions, MediaImageCacheEvictor, TimelineTileBoundsRegistry, FullResFileCache, ShareCache
│   ├── permissions/        # MediaPermissions (full vs. partial access + ACCESS_MEDIA_LOCATION), MediaWriteConsent, MediaDeleteConsent
│   ├── navigation/         # NavHost routes (MainScreen root + pushed detail/settings routes), ViewerSource contract
│   └── state/              # BootstrapState
│
├── data/                   # Repositories & Data Sources
│   ├── repository/
│   │   ├── MediaRepositoryImpl.kt
│   │   ├── TimelineProjectionStore.kt
│   │   ├── DeviceFolderProjectionSource.kt
│   │   ├── MediaDetailsRepositoryImpl.kt
│   │   ├── MediaMutationRepositoryImpl.kt
│   │   ├── DeviceFolderRepositoryImpl.kt
│   │   ├── UploadQueueRepositoryImpl.kt
│   │   ├── UploadHistoryRepositoryImpl.kt
│   │   ├── AlbumRepositoryImpl.kt
│   │   └── AuthRepositoryImpl.kt
│   └── datasource/
│       └── local/          # MediaStoreDataSource, MediaStoreUploadFiles, LocalMediaMapper, LocalMediaInfoReader, LocalFileOverwriteHelper
│
├── domain/                 # Pure Kotlin business logic & UseCases
│   ├── model/              # MediaAccess, DeviceFolderRules, PassOneDeduplication, ScanGuards, TimelineLayout, MediaDetails, MediaMutationPolicy, UploadSummary, VideoPlayback
│   ├── repository/         # Repository & Store Interfaces (AuthRepository, MediaRepository, DeviceFolderRepository, UploadQueueStore, UploadHistoryStore, BackupPreferencesSource, LocalMediaStore, ScanStateStore)
│   └── usecase/
│       ├── CalculateTimelineLayoutUseCase.kt
│       ├── ObserveTimelineUseCase.kt
│       ├── SyncTimelineUseCase.kt
│       ├── ScanLocalMediaUseCase.kt
│       ├── LocalMediaReconciler.kt
│       ├── PassTwoReconciler.kt
│       ├── RotateMediaUseCase.kt
│       ├── EditMediaDateTimeUseCase.kt
│       ├── EnqueueBackupUseCase.kt
│       ├── DeleteMediaUseCase.kt
│       └── FreeUpSpaceUseCase.kt
│
├── work/                   # WorkManager background workers
│   ├── UploadWorker.kt     # TUS auto-upload execution (Constrained WorkManager / Foreground or UIDT for manual)
│   ├── UploadQueueRunner.kt
│   └── LocalScanWorker.kt  # Periodic/TriggerContentUri MediaStore reconciliation
│
├── ui/
│   └── theme/              # Color.kt, Shape.kt, Theme.kt, Type.kt (M3 Dynamic Color + LocalSemanticColors)
│
└── features/               # Presentation layer (Compose UI + ViewModels)
    ├── auth/               # Login screen, Server URL & LAN discovery
    ├── main/               # MainScreen shell, AuthenticatedSession, LibrarySyncCoordinator, FloatingBottomNav, PhotosTopBar, AvatarMenuSheet, PullToRefreshState
    ├── timeline/           # Justified row gallery view, multi-select state & reusable grid components
    │   └── components/     # JustifiedMediaGrid, TimelineRows, TimelineTile, TimelineScrubber, TimelineScrubberYearMarks, TimelineTopPinEffect, SelectionTopOverlay, SelectionBottomSheet, DeleteMediaSheet
    ├── viewer/             # Media viewer (HorizontalPager, Telephoto, Media3, Info Panel)
    │   └── components/     # ZoomablePhotoPage, VideoPlayerPage, MediaInfoPanel, DateTimeEditDialog, PlaybackSpeedDialog
    ├── folders/            # CollectionsTabContent, DeviceFoldersScreen ("On this device"), & DeviceFolderDetailScreen
    ├── albums/             # Phase 5: Albums listing, AlbumDetailScreen (reusing JustifiedMediaGrid), & shared AlbumPickerBottomSheet
    └── backup/             # BackupSettingsScreen, BackupOptionsScreen, BackupDeviceFoldersScreen, UploadActivityScreen & FreeUpSpace UI
```