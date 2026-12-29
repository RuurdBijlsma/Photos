# Phase 10F — GPS Location Editing (`EditMediaLocationUseCase`) & End-to-End Verification Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add full Add / Edit / Remove GPS location support for `CLOUD_ONLY`, `SYNCED`, and `LOCAL_ONLY` items, with strict permission, ownership, MIME, and active-upload guards, plus the viewer info-panel states and the interactive pin-picker dialog.

**Architecture:** Pure eligibility/validation/request-building lives in `MediaMutationPolicy`. `EditMediaLocationUseCase` mirrors `EditMediaDateTimeUseCase` (partial `PUT` on server-backed items, `ExifInterface` + `MediaStore.createWriteRequest` for `LOCAL_ONLY`), with cache eviction and sync invalidation. `ViewerLocationCoordinator` mirrors `ViewerDateTimeCoordinator`, running commits on `commitScope` under the shared mutation lock, patching `localInfoById` immediately for local edits and reloading `/item` for server-backed edits. `LocationEditState` lives in `MediaViewerUiState`; `MediaLocationSection` renders the three states from `MediaInfoPanel`; `LocationPickerDialog` hosts a `textureMode(true)` MapLibre picker.

**Tech Stack:** Kotlin, Jetpack Compose, Material 3, MapLibre Android SDK, `androidx.exifinterface.media.ExifInterface`, `MediaStore.createWriteRequest`, Retrofit/kotlinx-serialization, kotlinx.coroutines Flow, JUnit 4.

**Spec:** `Z_MOBILE_DOCS/TODO/phase_10.md` §10F (lines 194–263).

## Global Constraints

- Android commands run from `android/`. Format with `./gradlew spotlessApply` before the final `./gradlew qualityCheck`.
- No backend, web, SQL, or proto changes; no `./scripts/update_sqlx.ps1`. `UpdateMediaItemRequestDto.gps` (`PatchField<GpsEditDto>`) and server `validate_gps` / `apply_gps_write` already exist.
- No new dependencies: MapLibre, Compose, and ExifInterface are already on the classpath.
- Never use `android.util.Log` (Timber only, though this feature should not log).
- Every new ViewModel constructor parameter and `LocalFileOverwriteHelper` method has a default, so existing tests and fakes keep compiling.
- `MediaWriteConsent` stays hosted at the `AuthenticatedSession` root; do not add a second consent launcher.
- `MediaInfoFormat.coordinates` keeps `"%.5f, %.5f"` for the info section (existing tests in `MediaInfoFormatTest` / `MediaInfoUiModelTest` stay green); the picker's tappable badge uses the cardinal format matching `EditLocationCard.vue` (`"52.3676° N, 4.9041° E"`).
- Keep the existing `canEditDateTime` / `canEditTimezone` / `canEditCaption` behavior untouched; new location helpers are additive.
- `@Immutable` on new UI state data classes.

## Review Focus

- `canEditLocation` must return `false` for unowned, transferring, offline/missing-details cloud items, and for `LOCAL_ONLY` videos, HEIC/AVIF/GIF, missing `localContentUri`, or missing `ACCESS_MEDIA_LOCATION`. `LOCAL_ONLY` without permission must show the permission row, **never** `"No location"` / `"Add location"`.
- `SYNCED` photos and `LOCAL_ONLY` request `MediaStore.createWriteRequest` **before** `PUT` / EXIF write; denied consent aborts before any network call (`WriteConsentDeniedException`). `SYNCED` videos skip consent, overwrite, and full-res eviction.
- Active-transfer guard exists both at open/save eligibility (`isTransferringProvider`) and directly against `uploadQueueStore.getByMediaId(item.id)?.status?.isActiveTransfer == true` inside the `commitScope` block. `mutatingIds` stays held until the background commit finishes even if the viewer closes.
- Back precedence: location dialog → date-time/caption dialogs → info panel → predictive back. All `BackHandler` / `PredictiveBackHandler` guards on `MediaViewerScreen` include `uiState.locationEditState == null`.
- `LOCAL_ONLY` updates `localInfoById` immediately (and triggers `imageRevision` bump only on healed stale overwrite); server-backed edits reload `/item` so reverse-geocoded place label/weather appear. `SYNCED` photo `PUT` success + overwrite failure marks the item stale and emits `"Updated on the server, but this phone's copy wasn't updated"`.
- `removeGps` clears all 11 core GPS tags (plus the optional direction/speed/dest-bearing/h-positioning-error tags).
- `LocationPickerDialog` is only composed while `locationEditState != null`, uses `textureMode(true)`, and its MapView/marker are disposed with the dialog; `BackHandler` dismisses only when not saving.

---

### Task 1: Policy helpers and tests

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/domain/model/MediaMutationPolicy.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/model/MediaMutationPolicyTest.kt`

**Interfaces:**
- Consumes: `TimelineMediaProjection`, `MediaDetails`, `LocalMediaInfo`, `UpdateMediaItemRequestDto.gps`, `GpsEditDto`, `PatchField`.
- Produces:
  - `MediaMutationPolicy.canEditLocation(item, details, localInfo, isOnline, hasLocationPermission: Boolean, isTransferring = false, isOwned = true): Boolean`
  - `MediaMutationPolicy.isLocalLocationWritable(item, localInfo): Boolean`
  - `MediaMutationPolicy.needsLocationPermission(item, hasLocationPermission): Boolean`
  - `MediaMutationPolicy.buildGpsUpdateRequest(initialLatitude: Double?, initialLongitude: Double?, editedLatitude: Double?, editedLongitude: Double?): UpdateMediaItemRequestDto?`
  - `MediaMutationPolicy.isValidCoordinates(latitude: Double, longitude: Double): Boolean`
  - `MediaMutationPolicy.formatCardinalCoordinates(latitude: Double, longitude: Double): String?`

- [ ] **Step 1: Write failing `MediaMutationPolicyTest` cases**

Append to `MediaMutationPolicyTest` (reuse existing `item(...)`, `photo` helpers; add `GpsEditDto` import in both test and main file):

```kotlin
@Test
fun `location editing requires owned online details on cloud items and permission-gated writable local photos`() {
    assertTrue(
        MediaMutationPolicy.canEditLocation(
            item(), photo, localInfo = null, isOnline = true,
            hasLocationPermission = false,
        ),
    )
    assertTrue(
        MediaMutationPolicy.canEditLocation(
            item(isVideo = true),
            photo.copy(isVideo = true),
            localInfo = null,
            isOnline = true,
            hasLocationPermission = false,
        ),
    )
    assertFalse(MediaMutationPolicy.canEditLocation(item(), photo, null, isOnline = false, hasLocationPermission = true))
    assertFalse(
        MediaMutationPolicy.canEditLocation(
            item(), photo.copy(missingSince = "2026-01-01"), null, isOnline = true,
            hasLocationPermission = true,
        ),
    )
    assertFalse(MediaMutationPolicy.canEditLocation(item(), details = null, localInfo = null, isOnline = true, hasLocationPermission = true))
    assertFalse(MediaMutationPolicy.canEditLocation(item(), photo, null, isOnline = true, isOwned = false, hasLocationPermission = true))
    assertFalse(
        MediaMutationPolicy.canEditLocation(
            item(), photo, null, isOnline = true, isTransferring = true,
            hasLocationPermission = true,
        ),
    )

    val local = item(
        id = "local_1",
        cloudId = null,
        localContentUri = "content://media/external/images/media/1",
        syncStatus = SyncStatus.LOCAL_ONLY,
    )
    for (mime in listOf("image/jpeg", "image/jpg", "image/png", "image/webp")) {
        val info = LocalMediaInfo(mimeType = mime)
        assertTrue(mime, MediaMutationPolicy.canEditLocation(local, null, info, isOnline = false, hasLocationPermission = true))
        assertTrue(mime, MediaMutationPolicy.isLocalLocationWritable(local, info))
        assertFalse(mime, MediaMutationPolicy.canEditLocation(local, null, info, isOnline = false, hasLocationPermission = false))
    }
    for (mime in listOf("image/heic", "image/avif", "image/gif")) {
        assertFalse(mime, MediaMutationPolicy.canEditLocation(local, null, LocalMediaInfo(mimeType = mime), true, hasLocationPermission = true))
        assertFalse(mime, MediaMutationPolicy.isLocalLocationWritable(local, LocalMediaInfo(mimeType = mime)))
    }
    val localVideo = local.copy(isVideo = true)
    assertFalse(MediaMutationPolicy.canEditLocation(localVideo, null, LocalMediaInfo(mimeType = "video/mp4"), true, hasLocationPermission = true))
    assertFalse(MediaMutationPolicy.canEditLocation(local.copy(localContentUri = null), null, LocalMediaInfo(mimeType = "image/jpeg"), true, hasLocationPermission = true))
}

@Test
fun `permission prompt appears only for local-only items without ACCESS_MEDIA_LOCATION`() {
    val local = item(
        id = "local_1",
        cloudId = null,
        localContentUri = "content://media/external/images/media/1",
        syncStatus = SyncStatus.LOCAL_ONLY,
    )
    assertTrue(MediaMutationPolicy.needsLocationPermission(local, hasLocationPermission = false))
    assertFalse(MediaMutationPolicy.needsLocationPermission(local, hasLocationPermission = true))
    assertFalse(MediaMutationPolicy.needsLocationPermission(item(), hasLocationPermission = false))
    assertFalse(
        MediaMutationPolicy.needsLocationPermission(
            item(localContentUri = "content://media/1", syncStatus = SyncStatus.SYNCED),
            hasLocationPermission = false,
        ),
    )
}

@Test
fun `gps update request ignores no-ops, sets values, and clears on removal`() {
    assertNull(MediaMutationPolicy.buildGpsUpdateRequest(null, null, null, null))
    assertNull(MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, 52.0, 4.0))

    val add = MediaMutationPolicy.buildGpsUpdateRequest(null, null, 52.3676, 4.9041)!!
    assertEquals(PatchField.Value(GpsEditDto(52.3676, 4.9041)), add.gps)
    assertEquals(PatchField.Ignore, add.userCaption)
    assertEquals(PatchField.Ignore, add.timezoneOffsetSeconds)
    assertNull(add.takenAtLocal)

    val edit = MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, 53.0, 5.0)!!
    assertEquals(PatchField.Value(GpsEditDto(53.0, 5.0)), edit.gps)

    val remove = MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, null, null)!!
    assertEquals(PatchField.SetNull, remove.gps)

    assertTrue(
        runCatching {
            MediaMutationPolicy.buildGpsUpdateRequest(null, null, 91.0, 4.0)
        }.isFailure,
    )
    assertTrue(
        runCatching {
            MediaMutationPolicy.buildGpsUpdateRequest(null, null, 52.0, null)
        }.isFailure,
    )
}

@Test
fun `coordinate validation and cardinal formatting match the picker contract`() {
    assertTrue(MediaMutationPolicy.isValidCoordinates(90.0, 180.0))
    assertTrue(MediaMutationPolicy.isValidCoordinates(-90.0, -180.0))
    assertTrue(MediaMutationPolicy.isValidCoordinates(0.0, 0.0))
    assertFalse(MediaMutationPolicy.isValidCoordinates(90.0001, 0.0))
    assertFalse(MediaMutationPolicy.isValidCoordinates(0.0, -180.0001))
    assertFalse(MediaMutationPolicy.isValidCoordinates(Double.NaN, 0.0))
    assertFalse(MediaMutationPolicy.isValidCoordinates(0.0, Double.POSITIVE_INFINITY))

    assertEquals("52.3676° N, 4.9041° E", MediaMutationPolicy.formatCardinalCoordinates(52.3676, 4.9041))
    assertEquals("33.8688° S, 151.2093° E", MediaMutationPolicy.formatCardinalCoordinates(-33.8688, 151.2093))
    assertEquals("40.7128° N, 74.0060° W", MediaMutationPolicy.formatCardinalCoordinates(40.7128, -74.006))
    assertEquals("0.0000° N, 0.0000° E", MediaMutationPolicy.formatCardinalCoordinates(0.0, 0.0))
    assertNull(MediaMutationPolicy.formatCardinalCoordinates(Double.NaN, 0.0))
}
```

- [ ] **Step 2: Run tests to confirm they fail to compile**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.model.MediaMutationPolicyTest
```

Expected: FAIL — unresolved references to the new policy helpers.

- [ ] **Step 3: Implement helpers in `MediaMutationPolicy.kt`**

```kotlin
/**
 * Server-backed photos and videos need connectivity and loaded `/item` details; `LOCAL_ONLY`
 * photos need `ACCESS_MEDIA_LOCATION` and a locally rewritable still (JPEG/PNG/WebP).
 */
fun canEditLocation(
    item: TimelineMediaProjection,
    details: MediaDetails?,
    localInfo: LocalMediaInfo?,
    isOnline: Boolean,
    hasLocationPermission: Boolean,
    isTransferring: Boolean = false,
    isOwned: Boolean = true,
): Boolean {
    if (!isOwned) return false
    if (isTransferring) return false
    if (item.cloudId != null) {
        return isOnline && details != null && !details.isMissing
    }
    return hasLocationPermission && isLocalLocationWritable(item, localInfo)
}

fun isLocalLocationWritable(
    item: TimelineMediaProjection,
    localInfo: LocalMediaInfo?,
): Boolean {
    if (item.isVideo || item.localContentUri == null) return false
    val mimeType = localInfo?.mimeType?.lowercase(Locale.US)
    return mimeType in LOCAL_EXIF_WRITABLE_MIME_TYPES
}

/** Local-only rows read GPS through `setRequireOriginal`, which is stripped without this grant. */
fun needsLocationPermission(
    item: TimelineMediaProjection,
    hasLocationPermission: Boolean,
): Boolean = item.cloudId == null && item.localContentUri != null && !hasLocationPermission

/**
 * Builds the partial `PUT` payload for server-backed items; `null` on no-op, `SetNull` to remove,
 * `Value` to add/edit. Coordinates must be a valid pair when non-null.
 */
fun buildGpsUpdateRequest(
    initialLatitude: Double?,
    initialLongitude: Double?,
    editedLatitude: Double?,
    editedLongitude: Double?,
): UpdateMediaItemRequestDto? {
    val hasEdited = editedLatitude != null || editedLongitude != null
    if (hasEdited) {
        require(
            editedLatitude != null &&
                editedLongitude != null &&
                isValidCoordinates(editedLatitude, editedLongitude),
        ) { "Invalid coordinates" }
    }
    val gps = when {
        !hasEdited && initialLatitude == null && initialLongitude == null -> return null
        !hasEdited -> PatchField.SetNull
        editedLatitude == initialLatitude && editedLongitude == initialLongitude -> return null
        else -> PatchField.Value(GpsEditDto(editedLatitude!!, editedLongitude!!))
    }
    return UpdateMediaItemRequestDto(gps = gps)
}

fun isValidCoordinates(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() &&
        longitude.isFinite() &&
        latitude in -90.0..90.0 &&
        longitude in -180.0..180.0

/** Matches `EditLocationCard.vue`: `52.3676° N, 4.9041° E`. */
fun formatCardinalCoordinates(latitude: Double, longitude: Double): String? {
    if (!isValidCoordinates(latitude, longitude)) return null
    val latDir = if (latitude >= 0) "N" else "S"
    val lonDir = if (longitude >= 0) "E" else "W"
    return String.format(
        Locale.US,
        "%.4f° %s, %.4f° %s",
        abs(latitude),
        latDir,
        abs(longitude),
        lonDir,
    )
}
```

Add the `dev.ruurd.photos.core.network.dto.GpsEditDto` import (`Locale` and `kotlin.math.abs` are already imported in `MediaMutationPolicy.kt`).

- [ ] **Step 4: Run tests**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.model.MediaMutationPolicyTest
```

Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/domain/model/MediaMutationPolicy.kt android/app/src/test/java/dev/ruurd/photos/domain/model/MediaMutationPolicyTest.kt
git commit -m "feat: add GPS location eligibility and request helpers"
```

---

### Task 2: `LocalFileOverwriteHelper` GPS write/remove

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/data/datasource/local/LocalFileOverwriteHelper.kt`

**Interfaces:**
- Consumes: existing `editLocalExif(contentUri, applyTags)` in `MediaStoreFileOverwriteHelper`.
- Produces:
  - `LocalFileOverwriteHelper.writeGps(contentUri: String, latitude: Double, longitude: Double): Long?` (interface default `null`)
  - `LocalFileOverwriteHelper.removeGps(contentUri: String): Long?` (interface default `null`)

- [ ] **Step 1: Add interface methods with defaults**

In `LocalFileOverwriteHelper` interface, after `writeDateTime`:

```kotlin
/** Writes GPS latitude/longitude EXIF tags into a local JPEG/PNG/WebP; returns the new size or `null`. */
suspend fun writeGps(contentUri: String, latitude: Double, longitude: Double): Long? = null

/** Clears GPS EXIF tags from a local JPEG/PNG/WebP; returns the new size or `null`. */
suspend fun removeGps(contentUri: String): Long? = null
```

- [ ] **Step 2: Implement in `MediaStoreFileOverwriteHelper`**

```kotlin
override suspend fun writeGps(
    contentUri: String,
    latitude: Double,
    longitude: Double,
): Long? = editLocalExif(contentUri) {
    setLatLong(latitude, longitude)
}

override suspend fun removeGps(contentUri: String): Long? = editLocalExif(contentUri) {
    GPS_TAGS_TO_CLEAR.forEach { tag -> setAttribute(tag, null) }
}
```

`androidx.exifinterface.media.ExifInterface.setAttribute(tag, null)` removes the tag (documented behavior; exifinterface 1.4.2 is on the classpath and defines all listed `TAG_GPS_*` constants). Use a file-level/companion list:

```kotlin
private val GPS_TAGS_TO_CLEAR = listOf(
    ExifInterface.TAG_GPS_LATITUDE,
    ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE,
    ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE,
    ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_DATESTAMP,
    ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_PROCESSING_METHOD,
    ExifInterface.TAG_GPS_AREA_INFORMATION,
    ExifInterface.TAG_GPS_DOP,
    ExifInterface.TAG_GPS_IMG_DIRECTION,
    ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
    ExifInterface.TAG_GPS_SPEED,
    ExifInterface.TAG_GPS_SPEED_REF,
    ExifInterface.TAG_GPS_DEST_BEARING,
    ExifInterface.TAG_GPS_DEST_BEARING_REF,
    ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
)
```

- [ ] **Step 3: Compile check**

```powershell
./gradlew :app:compileDebugKotlin
```

Expected: BUILD SUCCESSFUL (existing test fakes inherit the default `null` implementations).

- [ ] **Step 4: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/data/datasource/local/LocalFileOverwriteHelper.kt
git commit -m "feat: add GPS EXIF write and clear to local overwrite helper"
```

---

### Task 3: `EditMediaLocationUseCase` and tests

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/domain/usecase/EditMediaLocationUseCase.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/domain/usecase/EditMediaLocationUseCaseTest.kt`

**Interfaces:**
- Consumes: `MediaRepository`, `MediaMutationRepository.updateItem`, `LocalFileOverwriteHelper.writeGps/removeGps/overwriteFromCloud`, `FullResFileStore`, `ShareFileStore`, `MediaDetailsRepository`, `MediaRefreshCoordinator`, `MediaMutationPolicy`.
- Produces:
  - `class EditMediaLocationUseCase(mediaRepository, mediaMutationRepository, localFileOverwriteHelper, fullResFileCache, shareCache = null, mediaDetailsRepository = null, mediaRefreshCoordinator = null)`
  - `data class Outcome(mediaId: String, cloudId: String?, localOverwriteSucceeded: Boolean = true, updatedLatitude: Double? = null, updatedLongitude: Double? = null, updatedSizeBytes: Long? = null, skippedNoOp: Boolean = false)`
  - `suspend fun commit(item, details, initialLatitude, initialLongitude, editedLatitude, editedLongitude, verifyWriteConsent: suspend (String) -> Boolean = { true }): Result<Outcome>`

- [ ] **Step 1: Write failing `EditMediaLocationUseCaseTest`**

Create the test file mirroring `EditMediaDateTimeUseCaseTest` (copy/adapt its private fakes: mutation repo, overwrite helper, full-res store, share store, details repo, refresh coordinator — extend the overwrite fake with `writeGps`/`removeGps` recording and configurable results). Cover:

```kotlin
@Test
fun `cloud-only edit sends partial gps PUT, evicts caches, invalidates coordinator, and syncs`() = runTest {
    // MediaEntity(id = "cloud_c1", cloudId = "c1", syncStatus = CLOUD_ONLY)
    // commit(initial = null, null; edited = 52.3676, 4.9041)
    // assert lastRequest.gps == PatchField.Value(GpsEditDto(52.3676, 4.9041))
    // assert fullRes.evictedCloudIds == listOf("c1")
    // assert shareCache.evictedIds == listOf("c1", "cloud_c1")
    // assert coordinator.invalidatedCloudIds == listOf("c1") && coordinator.syncCalls == 1
}

@Test
fun `cloud-only remove sends SetNull and no-op skips PUT and evictions`() = runTest {
    // remove: initial = 52.0, 4.0; edited = null, null -> SetNull
    // no-op: initial = edited = 52.0, 4.0 -> outcome.skippedNoOp, lastRequest == null, no evictions
}

@Test
fun `synced photo aborts before PUT when write consent is denied`() = runTest {
    // MediaEntity(id = "local_1", cloudId = "c1", localContentUri = "content://media/1", syncStatus = SYNCED)
    // verifyWriteConsent = { false } -> WriteConsentDeniedException, lastRequest == null, overwrittenUri == null
}

@Test
fun `synced photo requests consent before PUT, overwrites from cloud, and updates Room`() = runTest {
    // events = mutableListOf<String>(); verifyWriteConsent records "consent"; mutation repo records "put"
    // assert events == listOf("consent", "put")
    // overwriteSize = 4096L, details fileName = "photo.jpg"
    // assert overwrite.overwrittenUri == "content://media/1"
    // row.sizeBytes == 4096L, row.autoBackupSuppressed == false, row.blake3Hash == null
    // coordinator.clearedStaleIds == listOf("local_1")
    // fullRes.evictedCloudIds == listOf("c1"); shareCache.evictedIds == listOf("c1", "local_1")
}

@Test
fun `synced photo marks stale when post-PUT local overwrite fails`() = runTest {
    // overwriteSize = null -> outcome.localOverwriteSucceeded == false
    // coordinator.markedStaleIds == listOf("local_1"); syncCalls == 1
}

@Test
fun `synced video sends PUT and skips consent, overwrite, and full-res eviction`() = runTest {
    // MediaEntity(id = "local_v1", cloudId = "v1", localContentUri = "content://media/video/1", isVideo = true, SYNCED)
    // verifyWriteConsent = { error("must not be asked") }
    // outcome.localOverwriteSucceeded == true; overwrite.overwrittenUri == null
    // fullRes.evictedCloudIds.isEmpty(); shareCache.evictedIds == listOf("v1", "local_v1")
}

@Test
fun `local-only photo writes gps and updates Room`() = runTest {
    // MediaEntity(id = "local_1", localContentUri = "content://media/1", sizeBytes = 100L, blake3Hash = "old", LOCAL_ONLY)
    // writeGpsSize = 2048L; commit(edited = 52.3676, 4.9041)
    // overwrite.writtenGps == Triple("content://media/1", 52.3676, 4.9041)
    // outcome.updatedSizeBytes == 2048L, outcome.updatedLatitude == 52.3676, outcome.updatedLongitude == 4.9041
    // row.sizeBytes == 2048L, row.blake3Hash == null
    // shareCache.evictedIds == listOf("local_1")
    // mutations.lastRequest == null; coordinator.syncCalls == 0
}

@Test
fun `local-only remove clears gps and no-op skips write`() = runTest {
    // commit(initial = 52.0, 4.0; edited = null, null) -> removeGps called, outcome.updatedLatitude == null
    // commit(initial = 52.0, 4.0; edited = 52.0, 4.0) -> skippedNoOp, removeGps/writeGps not called
}

@Test
fun `invalid coordinates, missing server item, local-only video, and cancellation behave cleanly`() = runTest {
    // invalid edited pair (91.0, 4.0) -> failure, no PUT
    // details.missingSince != null -> failure, no PUT
    // local-only video -> failure, no overwrite
    // overwrite helper throwing CancellationException -> commit rethrows CancellationException (assertFailsWith)
}
```

Use `runTest` from `kotlinx.coroutines.test`; `assertFailsWith<CancellationException>` for the cancellation case.

- [ ] **Step 2: Run test to confirm failure**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.usecase.EditMediaLocationUseCaseTest
```

Expected: FAIL — `EditMediaLocationUseCase` unresolved.

- [ ] **Step 3: Implement `EditMediaLocationUseCase.kt`**

Mirror `EditMediaDateTimeUseCase`:

```kotlin
package dev.ruurd.photos.domain.usecase

// imports mirror EditMediaDateTimeUseCase plus MediaMutationPolicy / WriteConsentDeniedException

class EditMediaLocationUseCase(
    private val mediaRepository: MediaRepository,
    private val mediaMutationRepository: MediaMutationRepository,
    private val localFileOverwriteHelper: LocalFileOverwriteHelper,
    private val fullResFileCache: FullResFileStore,
    private val shareCache: ShareFileStore? = null,
    private val mediaDetailsRepository: MediaDetailsRepository? = null,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator? = null,
) {
    data class Outcome(
        val mediaId: String,
        val cloudId: String?,
        /** False when the server `PUT` succeeded while rewriting the phone's `SYNCED` photo failed. */
        val localOverwriteSucceeded: Boolean = true,
        val updatedLatitude: Double? = null,
        val updatedLongitude: Double? = null,
        val updatedSizeBytes: Long? = null,
        val skippedNoOp: Boolean = false,
    )

    suspend fun commit(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
        verifyWriteConsent: suspend (contentUri: String) -> Boolean = { true },
    ): Result<Outcome> = try {
        if (details?.isMissing == true) {
            return Result.failure(IllegalStateException("Media file is missing from server disk"))
        }
        val outcome = when (item.syncStatus) {
            SyncStatus.CLOUD_ONLY -> commitCloudOnly(item, initialLatitude, initialLongitude, editedLatitude, editedLongitude)
            SyncStatus.SYNCED -> commitSynced(
                item = item,
                details = details,
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
                verifyWriteConsent = verifyWriteConsent,
            )
            SyncStatus.LOCAL_ONLY -> commitLocalOnly(
                item = item,
                initialLatitude = initialLatitude,
                initialLongitude = initialLongitude,
                editedLatitude = editedLatitude,
                editedLongitude = editedLongitude,
                verifyWriteConsent = verifyWriteConsent,
            )
        }
        Result.success(outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
```

Implement the three private branches:

- `commitCloudOnly`:
  - `cloudId = requireNotNull(item.cloudId)`
  - `request = MediaMutationPolicy.buildGpsUpdateRequest(...) ?: return Outcome(mediaId = item.id, cloudId = cloudId, skippedNoOp = true)`
  - `mediaMutationRepository.updateItem(cloudId, request).getOrThrow()`
  - `fullResFileCache.evict(cloudId)`; `shareCache?.evict(cloudId)`; `shareCache?.evict(item.id)`; `invalidateAndSync(cloudId)`
  - `Outcome(mediaId = item.id, cloudId = cloudId, updatedLatitude = editedLatitude, updatedLongitude = editedLongitude)`
- `commitSynced`:
  - `cloudId = requireNotNull(item.cloudId)`
  - build request first (no-op returns `Outcome(..., skippedNoOp = true)` before consent)
  - `localUri = item.localContentUri`
  - `if (!item.isVideo && localUri != null && !verifyWriteConsent(localUri)) throw WriteConsentDeniedException()`
  - `mediaMutationRepository.updateItem(cloudId, request).getOrThrow()`
  - `shareCache?.evict(cloudId)`; `shareCache?.evict(item.id)`
  - `var localOverwriteSucceeded = true`; `var updatedSizeBytes: Long? = null`
  - `if (!item.isVideo) { fullResFileCache.evict(cloudId); if (localUri != null) { val overwrittenSize = localFileOverwriteHelper.overwriteFromCloud(cloudId, localUri, details?.fileName); if (overwrittenSize != null) { updatedSizeBytes = overwrittenSize; mediaRepository.withTransaction { row = getById(item.id) ?: return@withTransaction; upsert(row.copy(sizeBytes = overwrittenSize, autoBackupSuppressed = false, blake3Hash = null)) }; mediaRefreshCoordinator?.clearLocalOverwriteStale(item.id) } else { localOverwriteSucceeded = false; mediaRefreshCoordinator?.markLocalOverwriteStale(item.id) } } }`
  - `invalidateAndSync(cloudId)`
  - return `Outcome(mediaId = item.id, cloudId = cloudId, localOverwriteSucceeded = localOverwriteSucceeded, updatedLatitude = editedLatitude, updatedLongitude = editedLongitude, updatedSizeBytes = updatedSizeBytes)`
- `commitLocalOnly`:
  - `require(!item.isVideo) { "Local-only videos cannot edit location before backup" }`
  - `contentUri = requireNotNull(item.localContentUri) { "Local-only item without a content uri" }`
  - `if (MediaMutationPolicy.buildGpsUpdateRequest(initialLatitude, initialLongitude, editedLatitude, editedLongitude) == null) return Outcome(mediaId = item.id, cloudId = null, skippedNoOp = true)` (this also rejects invalid pairs via `require`)
  - `if (!verifyWriteConsent(contentUri)) throw WriteConsentDeniedException()`
  - `newSizeBytes = requireNotNull(if (editedLatitude != null && editedLongitude != null) localFileOverwriteHelper.writeGps(contentUri, editedLatitude, editedLongitude) else localFileOverwriteHelper.removeGps(contentUri)) { "Could not write GPS metadata" }`
  - `mediaRepository.withTransaction { val row = getById(item.id) ?: return@withTransaction; upsert(row.copy(sizeBytes = newSizeBytes, blake3Hash = null)) }`
  - `shareCache?.evict(item.id)`
  - `Outcome(mediaId = item.id, cloudId = null, updatedLatitude = editedLatitude, updatedLongitude = editedLongitude, updatedSizeBytes = newSizeBytes)`
- `invalidateAndSync(cloudId)` copy from `EditMediaDateTimeUseCase`: `mediaDetailsRepository?.evict(listOf(cloudId))`, `mediaRefreshCoordinator?.invalidateCloudItems(listOf(cloudId))`, `try { mediaRefreshCoordinator?.syncNowAndAwait() } catch (CancellationException) { throw } catch (_: Exception) {}`.

- [ ] **Step 4: Run tests**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.domain.usecase.EditMediaLocationUseCaseTest
```

Expected: PASS.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/domain/usecase/EditMediaLocationUseCase.kt android/app/src/test/java/dev/ruurd/photos/domain/usecase/EditMediaLocationUseCaseTest.kt
git commit -m "feat: add EditMediaLocationUseCase for cloud, synced, and local items"
```

---

### Task 4: Viewer state, coordinator, ViewModel and AppContainer wiring

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerUiState.kt`
- Create: `android/app/src/main/java/dev/ruurd/photos/features/viewer/ViewerLocationCoordinator.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/ViewerMetadataLoader.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerViewModel.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt`
- Test: `android/app/src/test/java/dev/ruurd/photos/features/viewer/MediaViewerViewModelTest.kt`

**Interfaces:**
- Produces:
  - `@Immutable data class LocationEditState(mediaId: String, initialLatitude: Double?, initialLongitude: Double?, isSaving: Boolean = false, errorMessage: String? = null)` and `MediaViewerUiState.locationEditState: LocationEditState? = null`
  - `ViewerLocationCoordinator` with `openEditor(mediaId: String? = null)`, `dismissEditor()`, `dismissEditorIfNotSaving()`, `saveEdit(editedLatitude: Double?, editedLongitude: Double?)`
  - `ViewerMetadataLoader.reloadActiveItemInfo()`
  - `MediaViewerViewModel` methods `openLocationEditor(mediaId: String? = null)`, `dismissLocationEditor()`, `saveLocationEdit(latitude: Double?, longitude: Double?)`, `onLocationPermissionGranted()`
  - New optional `MediaViewerViewModel` params: `editMediaLocationUseCase: EditMediaLocationUseCase? = null`, `hasLocationPermissionProvider: () -> Boolean = { true }`
  - `DefaultAppContainer` lazy `editMediaLocationUseCase` passed into `MediaViewerViewModel` along with `hasLocationPermissionProvider = { MediaPermissions.hasLocationAccess(context) }`

- [ ] **Step 1: Add state and coordinator**

In `MediaViewerUiState.kt`, below `CaptionEditState`:

```kotlin
@Immutable
data class LocationEditState(
    val mediaId: String,
    val initialLatitude: Double?,
    val initialLongitude: Double?,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)
```

and in `MediaViewerUiState` after `captionEditState`:

```kotlin
/** Active GPS location picker state, if open. */
val locationEditState: LocationEditState? = null,
```

Create `ViewerLocationCoordinator.kt` mirroring `ViewerDateTimeCoordinator.kt` (same imports pattern, same `grantedConsentIds` cache, same `startMutation`/`finishMutation`/`markLocalOverwriteStale`/`clearLocalOverwriteStale`/`requestAndAwaitWriteConsent`/`detailsFor` helpers):

```kotlin
internal class ViewerLocationCoordinator(
    private val viewModelScope: CoroutineScope,
    private val commitScope: CoroutineScope,
    private val uiState: MutableStateFlow<MediaViewerUiState>,
    private val messages: MutableSharedFlow<String>,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator?,
    private val editMediaLocationUseCase: EditMediaLocationUseCase?,
    private val mediaWriteConsent: MediaWriteConsent?,
    private val imageCacheEvictor: MediaImageCacheEvictor?,
    private val uploadQueueStore: UploadQueueStore? = null,
    private val isOnlineProvider: () -> Boolean,
    private val isTransferringProvider: (mediaId: String) -> Boolean = { false },
    private val hasLocationPermissionProvider: () -> Boolean = { true },
    private val onLocalMutationChanged: (mediaId: String, active: Boolean) -> Unit = { _, _ -> },
    private val onLocalStaleOverwriteChanged: (mediaId: String, stale: Boolean) -> Unit = { _, _ -> },
    private val onLocalImageRevisionBump: (mediaId: String) -> Unit = {},
    private val onLocalFileBytesModified: (mediaId: String) -> Unit = {},
    private val onFullResRefreshNeeded: (TimelineMediaProjection) -> Unit = {},
)
```

- `openEditor(mediaId: String? = null)`: resolve target item; return if `item.id in state.mutatingIds || (state.pendingRotationById[item.id] ?: 0) != 0`; compute `details`, `localInfo`, `isOnline`, `isOwned`, `isTransferring`; if `!MediaMutationPolicy.canEditLocation(item = item, details = details, localInfo = localInfo, isOnline = isOnline, hasLocationPermission = hasLocationPermissionProvider(), isTransferring = isTransferring, isOwned = isOwned)`, emit message:
  - `!isOwned` → `"Can't edit location for another user's item"`
  - `isTransferring` → `"Wait for the upload to finish before editing location"`
  - `item.cloudId != null && !isOnline` → `"Connect to the internet to edit location"`
  - `!hasLocationPermissionProvider()` → `"Allow location access to edit location"`
  - else → `"Can't edit location for this item"`
  Resolve initial coords: `val place = details?.place; val initialLatitude = place?.latitude ?: localInfo?.latitude; val initialLongitude = place?.longitude ?: localInfo?.longitude`. Then set `locationEditState = LocationEditState(mediaId = item.id, initialLatitude = initialLatitude, initialLongitude = initialLongitude)`.
- `dismissEditor()`: no-op while `isSaving`; else clear `locationEditState`.
- `dismissEditorIfNotSaving()`: clear `locationEditState` when not saving.
- `saveEdit(editedLatitude: Double?, editedLongitude: Double?)`:
  - return if no `locationEditState` or `isSaving`; find item (missing → clear state); return if `item.id in state.mutatingIds`.
  - if `isTransferringProvider(item.id)` → set `isSaving = false, errorMessage = UPLOAD_IN_PROGRESS_MESSAGE`; return.
  - validate: if either edited coord non-null and `(editedLatitude == null || editedLongitude == null || !MediaMutationPolicy.isValidCoordinates(editedLatitude, editedLongitude))` → set `errorMessage = "Enter a valid latitude and longitude"`; return.
  - no-op: if `MediaMutationPolicy.buildGpsUpdateRequest(editState.initialLatitude, editState.initialLongitude, editedLatitude, editedLongitude) == null` → clear `locationEditState`; return.
  - `useCase = editMediaLocationUseCase ?: ...error("Location editing is unavailable")`.
  - `details = state.detailsFor(item)`; `wasStale = item.id in state.localOverwriteFailedIds`.
  - set `isSaving = true, errorMessage = null`; `startMutation(item.id)`.
  - `commitScope.async { try { if (uploadQueueStore?.getByMediaId(item.id)?.status?.isActiveTransfer == true) return@async Result.failure(ActiveUploadInProgressException()); useCase.commit(item, details, editState.initialLatitude, editState.initialLongitude, editedLatitude, editedLongitude, verifyWriteConsent = { uri -> requestAndAwaitWriteConsent(item.id, uri) }).also { result -> val outcome = result.getOrNull(); if (outcome != null && !outcome.skippedNoOp && !item.isVideo && item.localContentUri != null && outcome.localOverwriteSucceeded) { if (wasStale) try { imageCacheEvictor?.evict(item) } catch (e: CancellationException) { throw e } catch (_: Exception) {}; onLocalFileBytesModified(item.id) } } } finally { finishMutation(item.id) } }`
  - `viewModelScope.launch { commitDeferred.await().onSuccess { outcome -> onSaveSucceeded(...) }.onFailure { error -> update errorMessage on active edit for same mediaId } }`
- `onSaveSucceeded(item, details, editedLatitude, editedLongitude, wasStale, outcome)`:
  - stale messaging exactly like date-time: if `!outcome.localOverwriteSucceeded` → `markLocalOverwriteStale(item.id)`, emit `"Updated on the server, but this phone's copy wasn't updated"`; else if `item.cloudId != null && !item.isVideo` → `clearLocalOverwriteStale(item.id)`, and if `wasStale` → `onLocalImageRevisionBump(item.id)`.
  - `cloudId = item.cloudId`
  - `freshDetails = if (cloudId != null) try { mediaDetailsRepository.get(cloudId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } else null`
  - `uiState.update` (keep the date-time `onSaveSucceeded` structure, including its `items.any { it.id == item.id }` guard around `nextDetails`): clear `locationEditState` if it matches `item.id`; if `cloudId != null`: remove `fullResFiles[item.id]`; `nextDetails`: use `freshDetails` when non-null (patching `sizeBytes = outcome.updatedSizeBytes ?: freshDetails.sizeBytes`), else if `details != null` patch fallback: `place = if (editedLatitude != null && editedLongitude != null) PlaceDetails(latitude = editedLatitude, longitude = editedLongitude) else null`, `sizeBytes = outcome.updatedSizeBytes ?: details.sizeBytes`; `localInfoById`: when `!item.isVideo && item.localContentUri != null && outcome.localOverwriteSucceeded && !outcome.skippedNoOp`, patch `existingLocalInfo` via `copy(latitude = editedLatitude, longitude = editedLongitude, sizeBytes = outcome.updatedSizeBytes ?: existingLocalInfo.sizeBytes)`. Else (`cloudId == null`): patch `existingLocalInfo` (eligibility requires non-null `localInfo` for `LOCAL_ONLY`, but guard null defensively) with the same `copy(latitude = editedLatitude, longitude = editedLongitude, sizeBytes = outcome.updatedSizeBytes ?: existingLocalInfo.sizeBytes)`.
  - after update, if `cloudId != null && !item.isVideo && !outcome.skippedNoOp`: find current active item; if active and `(currentItem.localContentUri == null || !outcome.localOverwriteSucceeded)` → `onFullResRefreshNeeded(currentItem)`.
- `formatLocationEditError(error, isVideo)`:
  - `ActiveUploadInProgressException` → `"Wait for the upload to finish before editing location"`
  - `WriteConsentDeniedException` → `"Permission required to update device copy"`
  - `MutationException`: `detail = message?.takeIf { it.isNotBlank() }`; if `httpCode == 500 && isVideo && detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true)` → `"Server couldn't update this video's location (some containers like .mkv, .avi, or .webm don't support embedded location tags)"`; else if `detail != null && !detail.equals(GENERIC_SERVER_INTERNAL_ERROR, ignoreCase = true)` → `detail`; else `"Server couldn't update location"`
  - `IOException` → `"Couldn't reach the server. Check your connection and try again."`
  - else → `error.message?.takeIf { it.isNotBlank() } ?: "Couldn't update location"`

- [ ] **Step 2: Wire metadata reload and ViewModel**

In `ViewerMetadataLoader`, add:

```kotlin
/** Re-reads the active item's info; used after `ACCESS_MEDIA_LOCATION` is granted. */
fun reloadActiveItemInfo() {
    val state = uiState.value
    val item = state.items.firstOrNull { it.id == state.activeMediaId } ?: return
    loadActiveItemInfo(item)
}
```

In `MediaViewerViewModel`:
- constructor params (after `editMediaDateTimeUseCase`):
  ```kotlin
  editMediaLocationUseCase: EditMediaLocationUseCase? = null,
  hasLocationPermissionProvider: () -> Boolean = { true },
  ```
- instantiate `locationCoordinator` after `dateTimeCoordinator` with the same callback wiring as `dateTimeCoordinator` (`onLocalMutationChanged`, `onLocalStaleOverwriteChanged`, `onLocalImageRevisionBump`, `onLocalFileBytesModified = { mediaId -> onImageRevisionsChanged(setOf(mediaId)) }`, `onFullResRefreshNeeded = metadataLoader::requestFullRes`), plus `hasLocationPermissionProvider = hasLocationPermissionProvider`.
- `onPageChanged`: add `locationCoordinator.dismissEditorIfNotSaving()`.
- expose methods near date/time methods:
  ```kotlin
  fun openLocationEditor(mediaId: String? = null) = locationCoordinator.openEditor(mediaId)
  fun dismissLocationEditor() = locationCoordinator.dismissEditor()
  fun saveLocationEdit(latitude: Double?, longitude: Double?) = locationCoordinator.saveEdit(latitude, longitude)
  fun onLocationPermissionGranted() = metadataLoader.reloadActiveItemInfo()
  ```
- Import `EditMediaLocationUseCase`.

In `AppContainer.kt`:
- add imports `dev.ruurd.photos.core.permissions.MediaPermissions`, `dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase`.
- lazy val after `editMediaDateTimeUseCase`:
  ```kotlin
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
  ```
- pass `editMediaLocationUseCase = editMediaLocationUseCase` and `hasLocationPermissionProvider = { MediaPermissions.hasLocationAccess(context) }` in `mediaViewerViewModelFactory`.

- [ ] **Step 3: Add `MediaViewerViewModelTest` cases**

Add tests mirroring the date-time tests (reuse `FakeRotationMutationRepository`, `FakeRotationOverwriteHelper` extended with GPS methods, `FakeMutableMediaDetailsRepository`, `FakeLocalMediaInfoSource`, `FakeUploadQueueStore`):

1. `openLocationEditor uses server place for cloud items and sets initial coords` — cloud item with details `place = PlaceDetails(52.3676, 4.9041, name = "Amsterdam")`, assert `locationEditState` initial lat/lon and `isSaving == false`; then `viewModel.onPageChanged("anything")` and assert `locationEditState == null` (paging dismisses the picker).
2. `saveLocationEdit on cloud-only item updates details and closes picker` — use `FakeMutableMediaDetailsRepository(mutableMapOf("c1" to MediaDetails(cloudId = "c1", place = PlaceDetails(52.0, 4.0, name = "Amsterdam"))))`; open editor (initial 52.0, 4.0); update the backing `store["c1"] = MediaDetails(cloudId = "c1", place = PlaceDetails(53.0, 5.0, name = "Utrecht"))` (simulating server state after PUT); save `(53.0, 5.0)` with a real `EditMediaLocationUseCase`; `runCurrent()`; assert `locationEditState == null`, `detailsById["cloud_c1"]?.place?.latitude == 53.0`, `"cloud_c1" !in mutatingIds`, and the mutation repo recorded `gps = PatchField.Value(GpsEditDto(53.0, 5.0))`.
3. `saveLocationEdit on local-only item updates localInfo immediately` — LOCAL_ONLY JPEG entity (`sizeBytes = 100L`), `FakeLocalMediaInfoSource(LocalMediaInfo(mimeType = "image/jpeg"))` with `var response`; `hasLocationPermissionProvider = { true }`, `FakeRotationOverwriteHelper(writeGpsSize = 2048L)`; open editor then save `(52.3676, 4.9041)`; `runCurrent()`; assert `overwrite.writtenGps == listOf(Triple("content://media/external/images/media/1", 52.3676, 4.9041))`, `repo.getById("local_1")?.sizeBytes == 2048L`, `localInfoById["local_1"]?.latitude == 52.3676`, `.longitude == 4.9041`, `.sizeBytes == 2048L`, `locationEditState == null`. Do not assert `imageRevisionById` (that bump only happens for healed stale `SYNCED` overwrite).
4. `saveLocationEdit remove clears localInfo coordinates` — LOCAL_ONLY JPEG with `FakeLocalMediaInfoSource(LocalMediaInfo(mimeType = "image/jpeg", latitude = 52.0, longitude = 4.0))`; open then `saveLocationEdit(null, null)`; `runCurrent()`; assert `overwrite.removedGpsUris == listOf("content://media/external/images/media/1")`, `localInfoById["local_1"]?.latitude == null`, `.longitude == null`, `locationEditState == null`.
5. `saveLocationEdit rejects active upload checked directly against Room even before flow updates` — same stale-Flow pattern as date-time test at line 1575: `FakeUploadQueueStore(emitFlowUpdates = false)`, queue row `QUEUED`, open location editor, then upsert row to `UploadStatus.HASHING` without emitting flow; call `saveLocationEdit(52.0, 4.0)`; `runCurrent()`; assert `locationEditState?.isSaving == false`, `errorMessage` contains `"upload"` (case-insensitive), `overwrite.writtenGps.isEmpty()`, `mutatingIds.isEmpty()`.
6. `saveLocationEdit no-op closes picker without calling use case` — cloud item opened with initial `(52.0, 4.0)`, save the same pair; assert `locationEditState == null`, `mutations.updateCalls == 0`.
7. `openLocationEditor blocks local-only without ACCESS_MEDIA_LOCATION` — `hasLocationPermissionProvider = { false }`, LOCAL_ONLY JPEG; collect `viewModel.messages` with `backgroundScope.launch { viewModel.messages.collect { messages += it } }`, `runCurrent()`, call `openLocationEditor()`, `runCurrent()`; assert `locationEditState == null` and `messages == listOf("Allow location access to edit location")`.
8. `onLocationPermissionGranted reloads local info and publishes coordinates` — `FakeLocalMediaInfoSource` mutable (`var response`), start with `LocalMediaInfo(mimeType = "image/jpeg")`, settle local-only item (`onSettledPage`), set `source.response = LocalMediaInfo(mimeType = "image/jpeg", latitude = 52.0, longitude = 4.0)`, call `viewModel.onLocationPermissionGranted()`, `runCurrent()`, assert `localInfoById["local_1"]?.latitude == 52.0` and `source.requestedUris.size >= 2`.
9. `openLocationEditor is ignored while a location commit holds mutatingIds` — cloud item; use `FakeRotationMutationRepository(gate = CompletableDeferred<String?>())` for the location use case; open, save, `runCurrent()`; assert `"cloud_c1" in mutatingIds` and a second `openLocationEditor()` leaves `locationEditState == null`; complete gate with `"c1"`, `runCurrent()`, assert `"cloud_c1" !in mutatingIds`.

Adjust `FakeLocalMediaInfoSource` to `private class FakeLocalMediaInfoSource(var response: LocalMediaInfo? = null)` (existing call sites pass the first positional arg, so they keep compiling). Extend `FakeRotationOverwriteHelper` in `MediaViewerViewModelTest` with `var writeGpsSize: Long? = 100L`, `var removeGpsSize: Long? = 100L`, `val writtenGps = mutableListOf<Triple<String, Double, Double>>()`, `val removedGpsUris = mutableListOf<String>()`, and `override suspend fun writeGps(...)` / `removeGps(...)` recording and returning the configured sizes. Existing `FakeRotationOverwriteHelper()` usages stay source-compatible.

Note: `MediaViewerViewModel` needs `import dev.ruurd.photos.domain.usecase.EditMediaLocationUseCase` and its new constructor params added **after** `editMediaDateTimeUseCase` with defaults (`editMediaLocationUseCase: EditMediaLocationUseCase? = null`, `hasLocationPermissionProvider: () -> Boolean = { true }`), and `locationCoordinator` constructed after `dateTimeCoordinator` using the same `appScope ?: viewModelScope`/callback wiring, plus `hasLocationPermissionProvider = hasLocationPermissionProvider`. Do not forget `onPageChanged` also calls `locationCoordinator.dismissEditorIfNotSaving()` (asserted by test 1).

- [ ] **Step 4: Run tests**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.features.viewer.MediaViewerViewModelTest
```

Expected: PASS (all existing + new tests; compile errors in fakes fixed by default interface methods).

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerUiState.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/ViewerLocationCoordinator.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/ViewerMetadataLoader.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerViewModel.kt android/app/src/main/java/dev/ruurd/photos/di/AppContainer.kt android/app/src/test/java/dev/ruurd/photos/features/viewer/MediaViewerViewModelTest.kt
git commit -m "feat: add viewer location coordinator and location edit state"
```

---

### Task 5: Info-panel location states and pager wiring

**Files:**
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoPanel.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaViewerPager.kt`

**Interfaces:**
- Consumes: `MediaMutationPolicy.canEditLocation/isLocalLocationWritable/needsLocationPermission`.
- Produces:
  - `MediaLocationSection(latitude, longitude, placeLabel, coordinates, canEditLocation, needsLocationPermission, isLocalLocationWritable, modifier = Modifier, isOnline = true, isMiniMapActive = false, onEditLocation = {}, onRequestLocationPermission = {}, onOpenMap = null)`
  - `MediaInfoPanel` new params `canEditLocation = false`, `needsLocationPermission = false`, `isLocalLocationWritable = false`, `onEditLocation = {}`, `onRequestLocationPermission = {}`
  - `MediaViewerPager` new params `hasLocationPermission: Boolean = true`, `onEditLocation: (mediaId: String) -> Unit = {}`, `onRequestLocationPermission: () -> Unit = {}`

- [ ] **Step 1: Update `MediaLocationSection` in `MediaInfoSections.kt`**

Signature and body:

```kotlin
@Composable
internal fun MediaLocationSection(
    latitude: Double?,
    longitude: Double?,
    placeLabel: String?,
    coordinates: String?,
    canEditLocation: Boolean,
    needsLocationPermission: Boolean,
    isLocalLocationWritable: Boolean,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
    isMiniMapActive: Boolean = false,
    onEditLocation: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
) {
    val context = LocalContext.current
    val hasCoordinates = latitude != null && longitude != null
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier,
    ) {
        MediaInfoSectionTitle("Location")
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (hasCoordinates) {
                    MiniMapPreviewCard(
                        latitude = latitude,
                        longitude = longitude,
                        isOnline = isOnline,
                        isActive = isMiniMapActive,
                        onClick = onOpenMap?.let { openMap -> { openMap(latitude, longitude) } },
                    )
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LocationIcon()
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = placeLabel ?: "Pinned location",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            coordinates?.let { coords ->
                                Text(
                                    text = coords,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(
                            onClick = { openMaps(context, latitude, longitude) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Open in Maps")
                        }
                        if (canEditLocation) {
                            TextButton(
                                onClick = onEditLocation,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("Edit")
                            }
                        }
                    }
                } else if (canEditLocation) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LocationIcon()
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "No location",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onEditLocation) {
                            Text("Add location")
                        }
                    }
                } else if (needsLocationPermission) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LocationIcon()
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = if (isLocalLocationWritable) {
                                "Allow location access to view or edit GPS metadata"
                            } else {
                                "Allow location access to view GPS metadata"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestLocationPermission) {
                            Text("Allow")
                        }
                    }
                }
            }
        }
    }
}
```

Extract the existing 40dp circle icon block into a small private `LocationIcon()` composable to avoid triplication. If `hasCoordinates` and `needsLocationPermission` are both true, keep the coordinates row (edit stays hidden because `canEditLocation` is false). If `needsLocationPermission` is true and `canEditLocation` is false and there are no coordinates, the permission row wins over `"No location"`/`"Add location"`. Note `model.placeLabel != null` implies `model.latitude/longitude != null`: `placeLabel` comes from `details.place`, whose `PlaceDetails.latitude/longitude` are non-null, so the section body is never an empty card (keep the existing `model.placeLabel != null` term in the panel guard).

- [ ] **Step 2: Update `MediaInfoPanel.kt`**

Add params to `MediaInfoPanel(...)`:

```kotlin
canEditLocation: Boolean = false,
needsLocationPermission: Boolean = false,
isLocalLocationWritable: Boolean = false,
onEditLocation: () -> Unit = {},
onRequestLocationPermission: () -> Unit = {},
```

Replace the Location Section guard with:

```kotlin
val showLocationSection = !isBinMode && (
    (model.latitude != null && model.longitude != null) ||
        model.placeLabel != null ||
        canEditLocation ||
        needsLocationPermission
    )
if (showLocationSection) {
    MediaLocationSection(
        latitude = model.latitude,
        longitude = model.longitude,
        placeLabel = model.placeLabel,
        coordinates = model.coordinates,
        canEditLocation = canEditLocation,
        needsLocationPermission = needsLocationPermission,
        isLocalLocationWritable = isLocalLocationWritable,
        isOnline = isOnline,
        isMiniMapActive = isMiniMapActive,
        onEditLocation = onEditLocation,
        onRequestLocationPermission = onRequestLocationPermission,
        onOpenMap = onOpenMap,
    )
}
```

- [ ] **Step 3: Thread props through `MediaViewerPager.kt`**

Add to `MediaViewerPager(...)`, `MediaViewerPageContent(...)`, and `InlineMediaInfoPanelLayout(...)`:

```kotlin
hasLocationPermission: Boolean = true,
onEditLocation: (mediaId: String) -> Unit = {},
onRequestLocationPermission: () -> Unit = {},
```

(pass `onEditLocation`/`onRequestLocationPermission` down as the same types; in `MediaViewerPageContent` compute):

```kotlin
val canEditLocation = !uiState.isBinMode && !isMutating &&
    MediaMutationPolicy.canEditLocation(
        item = item,
        details = itemDetails,
        localInfo = itemLocalInfo,
        isOnline = isOnline,
        isTransferring = isTransferring,
        isOwned = isOwned,
        hasLocationPermission = hasLocationPermission,
    )
val needsLocationPermission = !uiState.isBinMode &&
    MediaMutationPolicy.needsLocationPermission(item, hasLocationPermission)
val isLocalLocationWritable = MediaMutationPolicy.isLocalLocationWritable(item, itemLocalInfo)
```

Pass into `InlineMediaInfoPanelLayout(..., canEditLocation = canEditLocation, needsLocationPermission = needsLocationPermission, isLocalLocationWritable = isLocalLocationWritable, onEditLocation = { onEditLocation(item.id) }, onRequestLocationPermission = onRequestLocationPermission, ...)`, and into `MediaInfoPanel(...)` with `onEditLocation = onEditLocation` (the zero-arg lambda).

- [ ] **Step 4: Compile check**

```powershell
./gradlew :app:compileDebugKotlin
```

Expected: BUILD SUCCESSFUL (`MediaViewerScreen` does not call the new pager params yet; defaults in Step 3 keep it compiling until Task 6 wires the screen).

- [ ] **Step 5: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoSections.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaInfoPanel.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/components/MediaViewerPager.kt
git commit -m "feat: add location states to the viewer info panel"
```

---

### Task 6: `LocationPickerDialog` and `MediaViewerScreen` wiring

**Files:**
- Create: `android/app/src/main/java/dev/ruurd/photos/features/viewer/components/LocationPickerDialog.kt`
- Modify: `android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerScreen.kt`

**Interfaces:**
- Consumes: `LocationEditState`, `MediaMutationPolicy.formatCardinalCoordinates/isValidCoordinates`, `MapLibreView(stylePreset, modifier, initialCamera, onMapReady, onStyleLoaded, onMapClick)`, `resolveMapStylePreset`, `MapStylePreset`, `MapInitialCamera`, `PhotosRadii.Dialog`, `MediaPermissions.hasLocationAccess/markLocationAccessPrompted`, `viewModel.openLocationEditor/dismissLocationEditor/saveLocationEdit/onLocationPermissionGranted`.
- Produces: `@Composable fun LocationPickerDialog(state: LocationEditState, onDismiss: () -> Unit, onSave: (latitude: Double?, longitude: Double?) -> Unit, modifier: Modifier = Modifier)`; `MediaViewerScreen` permission launcher, pager args, dialog host, and back-precedence guards.

- [ ] **Step 1: Implement the dialog**

Structure:

```kotlin
@Composable
fun LocationPickerDialog(
    state: LocationEditState,
    onDismiss: () -> Unit,
    onSave: (latitude: Double?, longitude: Double?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isEditingExisting = state.initialLatitude != null && state.initialLongitude != null
    var latitudeInput by rememberSaveable(state.mediaId, state.initialLatitude) {
        mutableStateOf(state.initialLatitude?.let(::formatCoordinateInput).orEmpty())
    }
    var longitudeInput by rememberSaveable(state.mediaId, state.initialLongitude) {
        mutableStateOf(state.initialLongitude?.let(::formatCoordinateInput).orEmpty())
    }
    var showManualInput by rememberSaveable { mutableStateOf(false) }

    val selectedLatitude = latitudeInput.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val selectedLongitude = longitudeInput.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val latitudeOutOfRange = latitudeInput.isNotBlank() &&
        (selectedLatitude == null || selectedLatitude !in -90.0..90.0)
    val longitudeOutOfRange = longitudeInput.isNotBlank() &&
        (selectedLongitude == null || selectedLongitude !in -180.0..180.0)
    val coordinatesValid = selectedLatitude != null &&
        selectedLongitude != null &&
        MediaMutationPolicy.isValidCoordinates(selectedLatitude, selectedLongitude)
    val cardinalLabel = if (coordinatesValid) {
        MediaMutationPolicy.formatCardinalCoordinates(selectedLatitude!!, selectedLongitude!!)
    } else {
        null
    }

    // Place search (submit-only async Geocoder; minSdk 35 so the API 33+ listener overload is
    // always available; Geocoder.isPresent() is not deprecated and gates the field).
    val geocoderAvailable = remember { Geocoder.isPresent() }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchGeneration by remember { mutableIntStateOf(0) }
    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var pinMarker by remember { mutableStateOf<Marker?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            searchGeneration++
            val map = mapInstance
            val marker = pinMarker
            if (map != null && marker != null) {
                runCatching { map.removeMarker(marker) }
            }
            pinMarker = null
        }
    }

    BackHandler {
        if (!state.isSaving) onDismiss()
    }

    Dialog(
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (isEditingExisting) "Edit Location" else "Add Location",
                    style = MaterialTheme.typography.titleLarge,
                )
                // Map picker card: height 240.dp, rounded 16.dp, clipToBounds
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(PhotosRadii.NestedCard)),
                ) {
                    MapLibreView(
                        stylePreset = resolveMapStylePreset(null, isSystemInDarkTheme()),
                        modifier = Modifier.fillMaxSize(),
                        initialCamera = remember(state.mediaId, state.initialLatitude, state.initialLongitude) {
                            if (state.initialLatitude != null && state.initialLongitude != null) {
                                MapInitialCamera.Center(state.initialLatitude, state.initialLongitude, 12.0)
                            } else {
                                MapInitialCamera.Center(20.0, 0.0, 2.0)
                            }
                        },
                        onMapReady = { map -> mapInstance = map },
                        onStyleLoaded = { _ -> styleReady = true },
                        onMapClick = { latLng ->
                            if (!state.isSaving) {
                                latitudeInput = formatCoordinateInput(latLng.latitude)
                                longitudeInput = formatCoordinateInput(latLng.longitude)
                            }
                        },
                    )
                }

                if (coordinatesValid) {
                    // Tappable tonal chip / assist chip showing cardinalLabel;
                    // onClick copies "${"%.6f".format(Locale.US, selectedLatitude)}, ${"%.6f".format(Locale.US, selectedLongitude)}"
                    // with ClipboardManager + ClipData.newPlainText("Coordinates", text).
                }

                Text(
                    text = "Tap the map to place the pin",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // "Enter manually" / "Hide input" TextButton toggles showManualInput.
                // When showManualInput: OutlinedTextField "Latitude" + "Longitude"
                // (KeyboardType.Decimal / Number, singleLine, enabled = !state.isSaving),
                // isError = latitudeOutOfRange / longitudeOutOfRange with supportingText
                // "Latitude must be between -90 and 90" / "Longitude must be between -180 and 180".
                // Editing either field updates the inputs and the pin.

                if (geocoderAvailable) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = {
                            searchQuery = it
                            searchError = null
                        },
                        label = { Text("Search place") },
                        singleLine = true,
                        enabled = !state.isSaving,
                        isError = searchError != null,
                        supportingText = searchError?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                val query = searchQuery.trim()
                                if (query.isNotEmpty()) {
                                    submitPlaceSearch(
                                        context = context,
                                        query = query,
                                        generation = ++searchGeneration,
                                        isCurrent = { gen -> gen == searchGeneration },
                                        onResult = { result ->
                                            latitudeInput = formatCoordinateInput(result.latitude)
                                            longitudeInput = formatCoordinateInput(result.longitude)
                                            searchError = null
                                            mapInstance?.let { map ->
                                                map.animateCamera(
                                                    CameraUpdateFactory.newLatLngZoom(
                                                        LatLng(result.latitude, result.longitude),
                                                        12.0,
                                                    ),
                                                )
                                            }
                                        },
                                        onError = { elapsed ->
                                            if (elapsed == searchGeneration) {
                                                searchError = "No place found"
                                            }
                                        },
                                    )
                                }
                            },
                        ),
                    )
                }

                state.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isEditingExisting) {
                        TextButton(
                            onClick = { onSave(null, null) },
                            enabled = !state.isSaving,
                        ) {
                            Text(
                                text = "Remove location",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !state.isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(selectedLatitude, selectedLongitude) },
                        enabled = coordinatesValid && !state.isSaving,
                    ) {
                        if (state.isSaving) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Saving…")
                        } else {
                            Text("Save")
                        }
                    }
                }
            }
        }
    }
}
```

Pin marker effect (in `LocationPickerDialog`):

```kotlin
LaunchedEffect(mapInstance, styleReady, selectedLatitude, selectedLongitude, coordinatesValid) {
    val map = mapInstance ?: return@LaunchedEffect
    if (!styleReady) return@LaunchedEffect
    pinMarker?.let { old -> runCatching { map.removeMarker(old) } }
    pinMarker = null
    if (coordinatesValid && selectedLatitude != null && selectedLongitude != null) {
        pinMarker = map.addMarker(
            MarkerOptions()
                .position(LatLng(selectedLatitude, selectedLongitude))
                .icon(IconFactory.getInstance(context).defaultMarker()),
        )
    }
}
```

MapLibre 13 uses `org.maplibre.android.annotations.Marker` / `MarkerOptions` / `IconFactory`; `Marker` has no `remove()` — remove via `map.removeMarker(marker)` and pass a default icon explicitly via `IconFactory.getInstance(context).defaultMarker()`.

`onStyleLoaded` should set `styleReady = true`; if `MapLibreView` recreates style, it fires again. When the dialog closes, the composable disposes `MapLibreView` (its own `DisposableEffect` calls `MapView.destroyOnce`) and the `DisposableEffect(Unit)` removes the marker and invalidates in-flight geocoder callbacks.

Helpers (file-private, near bottom):

```kotlin
private fun formatCoordinateInput(value: Double): String =
    String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')

private fun submitPlaceSearch(...) {
    val geocoder = Geocoder(context, Locale.getDefault())
    geocoder.getFromLocationName(
        query,
        1,
        object : Geocoder.GeocodeListener {
            override fun onGeocode(addresses: MutableList<Address>) {
                val first = addresses.firstOrNull()
                if (!isCurrent(generation)) return
                if (first == null) {
                    Handler(Looper.getMainLooper()).post { onError(generation) }
                } else {
                    Handler(Looper.getMainLooper()).post {
                        if (isCurrent(generation)) onResult(first.latitude to first.longitude)
                    }
                }
            }

            override fun onError(errorMessage: String?) {
                Handler(Looper.getMainLooper()).post {
                    if (isCurrent(generation)) onError(generation)
                }
            }
        },
    )
}
```

Using a `data class` or `Pair` for result; the geocoder listener may be called on a background thread, so post state updates to the main looper (Compose state writes). Wrap the `getFromLocationName` call in `runCatching` (devices without Play Services can throw `IOException`/`IllegalArgumentException`), posting `searchError = "Search isn't available"` to the main looper and incrementing `searchGeneration` on failure; no version check is needed because `minSdk = 35` > API 33.

The cardinal chip uses a tonal `Surface` (or `AssistChip` with a GPS icon) with `clickable(enabled = !state.isSaving)`, showing `cardinalLabel`, and a `ClipboardManager` copy of the six-decimal pair; `contentDescription` via text is fine. Inputs/chip actions respect `enabled = !state.isSaving`, and `onMapClick` ignores taps while saving.

- [ ] **Step 2: Wire `MediaViewerScreen.kt`**

Imports to add: `android.Manifest`, `android.net.Uri`, `android.provider.Settings`, `androidx.activity.compose.LocalActivity`, `androidx.activity.compose.rememberLauncherForActivityResult`, `androidx.activity.result.contract.ActivityResultContracts`, `androidx.compose.runtime.saveable.rememberSaveable`, `androidx.core.app.ActivityCompat`, `androidx.lifecycle.Lifecycle`, `androidx.lifecycle.LifecycleEventObserver`, `androidx.lifecycle.compose.LocalLifecycleOwner`, `dev.ruurd.photos.core.permissions.MediaPermissions`, `dev.ruurd.photos.features.viewer.components.LocationPickerDialog`.

Inside `MediaViewerScreen` (after `val context = LocalContext.current`):

```kotlin
val activity = LocalActivity.current
val lifecycleOwner = LocalLifecycleOwner.current
var hasLocationPermission by remember { mutableStateOf(MediaPermissions.hasLocationAccess(context)) }
var locationPermissionRequested by rememberSaveable { mutableStateOf(false) }
val locationPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
) { granted ->
    locationPermissionRequested = true
    MediaPermissions.markLocationAccessPrompted(context)
    val grantedNow = MediaPermissions.hasLocationAccess(context)
    hasLocationPermission = grantedNow
    if (granted || grantedNow) {
        viewModel.onLocationPermissionGranted()
    }
}
val requestLocationPermission: () -> Unit = {
    val permanentlyDenied = locationPermissionRequested &&
        activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
    if (permanentlyDenied) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } else {
        locationPermissionLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }
}
DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
            val granted = MediaPermissions.hasLocationAccess(context)
            if (granted != hasLocationPermission) {
                hasLocationPermission = granted
                if (granted) viewModel.onLocationPermissionGranted()
            }
        }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
}
```

Pass into `MediaViewerPager(...)`:

```kotlin
hasLocationPermission = hasLocationPermission,
onEditLocation = { mediaId -> viewModel.openLocationEditor(mediaId) },
onRequestLocationPermission = requestLocationPermission,
```

Back precedence:
- Add `uiState.locationEditState == null` to the info-panel `BackHandler`, the `PredictiveBackHandler`, and the opening-hero `BackHandler` conditions. (`LocationPickerDialog` owns its own `BackHandler` above the screen, so no extra screen-level location handler is needed; the guards keep back from acting on the viewer behind the dialog.)
- Host the dialog after `CaptionEditDialog`:

```kotlin
uiState.locationEditState?.let { editState ->
    LocationPickerDialog(
        state = editState,
        onDismiss = viewModel::dismissLocationEditor,
        onSave = viewModel::saveLocationEdit,
    )
}
```

- [ ] **Step 3: Compile and format**

```powershell
./gradlew spotlessApply
./gradlew :app:compileDebugKotlin
```

Expected: BUILD SUCCESSFUL. Fix any missing imports (`org.maplibre.android.camera.CameraUpdateFactory`, `org.maplibre.android.geometry.LatLng`, `org.maplibre.android.maps.MapLibreMap`, `org.maplibre.android.annotations.Marker`, `org.maplibre.android.annotations.MarkerOptions`, `org.maplibre.android.annotations.IconFactory`, `android.location.Geocoder`, `android.os.Handler`, `android.os.Looper`, `androidx.activity.compose.BackHandler`, `androidx.compose.ui.window.Dialog`, `androidx.compose.ui.window.DialogProperties`, `dev.ruurd.photos.features.map.components.MapLibreView`, `dev.ruurd.photos.domain.model.resolveMapStylePreset`, `dev.ruurd.photos.domain.model.MapInitialCamera`). Note `LocationPickerDialog` is public and has a `modifier` parameter (satisfies `ComposeModifierMissing` lint).

- [ ] **Step 4: Commit**

```powershell
git add android/app/src/main/java/dev/ruurd/photos/features/viewer/components/LocationPickerDialog.kt android/app/src/main/java/dev/ruurd/photos/features/viewer/MediaViewerScreen.kt
git commit -m "feat: add interactive MapLibre location picker dialog and viewer wiring"
```

---

### Task 7: Viewer stack state test and final verification

**Files:**
- Test: `android/app/src/test/java/dev/ruurd/photos/features/main/ViewerStackStateTest.kt`

- [ ] **Step 1: Extend `ViewerStackStateTest`**

In `saver restores persistent entries and drops ephemeral ones`, open an extra entry:

```kotlin
state.open(
    entryId = "e5",
    mediaId = "m5",
    sourceRect = null,
    sourceCorners = TileCornerRadii.Zero,
    source = ViewerSource.Map,
)
```

and assert `assertFalse("e5" in restored)` alongside the existing assertions. Add a new test:

```kotlin
@Test
fun `map route remains serializable for process-death restore`() {
    val route = MapRoute(focusLat = 52.1, focusLon = 4.9)
    assertEquals(route, Json.decodeFromString<MapRoute>(Json.encodeToString(route)))
}
```

with imports `dev.ruurd.photos.core.navigation.MapRoute`, `kotlinx.serialization.json.Json`, and `kotlinx.serialization.encodeToString`. (The existing `assertNull(decodeViewerSource(ViewerSource.Map.encode()))` already covers `ViewerSource.Map` dropping.)

- [ ] **Step 2: Run the focused test**

```powershell
./gradlew :app:testDebugUnitTest --tests dev.ruurd.photos.features.main.ViewerStackStateTest
```

Expected: PASS.

- [ ] **Step 3: Run formatting and the quality gate**

```powershell
./gradlew spotlessApply
./gradlew qualityCheck
```

Expected: PASS (Spotless, Android Lint + compose-lint-checks with warningsAsErrors, JVM unit tests, debug/release/benchmark builds). Fix any lint/compose issues in code rather than adding `lint.xml` entries.

- [ ] **Step 4: Commit**

```powershell
git add android/app/src/test/java/dev/ruurd/photos/features/main/ViewerStackStateTest.kt
git commit -m "test: cover ViewerSource.Map restore drop and MapRoute round-trip"
```

- [ ] **Step 5: On-device verification matrix (manual, from §10F)**

Run a debug/release build on a device with a real media library and check:

- GPS editing: Add / Edit / Remove on `CLOUD_ONLY` photo and video; `SYNCED` photo (verify local copy bytes/size match server after overwrite and the photo moves on `MapRoute`); `SYNCED` video (verify no local re-download); `LOCAL_ONLY` JPEG/PNG/WebP (verify `ExifInterface` + `MediaScannerConnection` persists new coordinates and `removeGps` clears all 11 core tags).
- `LOCAL_ONLY` without `ACCESS_MEDIA_LOCATION`: info panel shows the permission row instead of `"No location"` / `"Add location"`; granting opens/reloads coordinates in place (no viewer reopen); permanently denied opens app settings.
- Offline behavior: server GPS editing disabled with messaging; `LOCAL_ONLY` JPEG/PNG/WebP editing still works offline.
- Map entry points (`Collections → Places → Map`, `Explore → Map`), map styles (`LIBERTY`, `DARK_COLORFUL`, `SATELLITE` — zero API keys/errors), layer modes (`Markers` with thumbnails/clusters/video border, `Dots`, `Heatmap`), style switches re-registering layers.
- Date range filter updates points + bottom sheet immediately and clearing restores all items.
- Viewport bottom sheet (`JustifiedMediaGrid`, `BY_MONTH`, `GridScaleViewer.MAP`, `SelectionChrome`), tapping cluster filters leaves, tapping tile opens `ViewerSource.Map` viewer with hero open/dismiss and Jump to Timeline.
- Mini-map in `MediaInfoPanel`: smooth swiping, gesture isolation, tapping opens/flies `MapRoute(lat, lon)`, back returns to suspended viewer + info panel, `"Open in Maps"` launches `geo:`.
- Sign-out cleanup (`mapRepository` + `mapPreferencesSource` wiped).

- [ ] **Step 6: Backend / Web gates (no changes expected, confirm green)**

From `server/`:

```powershell
cargo fmt --all -- --check
cargo clippy --all-features
just test
```

From `web/`:

```powershell
npm run proto:gen
npm run lint
npm run build
```

Expected: PASS with no diff in `server/` or `web/` (only `android/` and the plan file changed).
