### Part 1: The Justified Horizontal Row Grid

The gallery layout is a **Justified Horizontal Row Layout** (linear partition), identical in principle to Google Photos
and the Ruurd Photos web app (`TimelineContainer.vue`). Every row is scaled so that items fit flush from screen edge to
edge with uniform gaps.

---

#### 1. Why `LazyColumn` Beats `LazyVerticalGrid` for Justified Layouts

`LazyVerticalGrid` is designed for fixed or adaptive column counts with rigid aspect-ratio spans. It forces irregular
span math and causes measurement recalculations during scrolling.

Instead, the cleanest and most performant pattern in Jetpack Compose is **a `LazyColumn` of precomputed rows** (shared
via `JustifiedMediaGrid` across `TimelineScreen`, `DeviceFolderDetailScreen`, and Phase 5+ album/search/location grids):

* Each item in the `LazyColumn` is a sealed `TimelineListItem` representing either a **Month Header** or a **Row of 2–5
  photos**, typed via `contentType` so Compose recycles row and header compositions independently without conditional
  header branches inside rows (plus an optional `leadingContent` slot above the grid for folder controls or album
  headers).
* In Compose, a row item is a `Row` containing photo composables with **explicit pixel-snapped `.width(item.widthDp)`
  and `.height(row.heightDp)`** (never `Modifier.weight(aspectRatio)`, which forces extra intrinsic/weighted measure
  passes).
* Measure the container width **once** at the grid level (`onSizeChanged` on `JustifiedMediaGrid`), never inside
  `LazyColumn` items.
* **Why this is fast:** Compose treats each row as a single virtualized element with uniform slot structure. Measurement
  overhead is virtually zero during scroll because row heights, item widths, and pixel target sizes are precomputed on
  background threads.

```
LazyColumn (contentType = leading_content? | Header | PhotoRow)
├── (Optional) Item 0: leadingContent (FolderControlsCard, AlbumHeader, ...)
├── Item 1: MonthHeaderUiItem("October")            // emitted when groupingMode == BY_MONTH
├── Item 2: TimelineRowUiItem(height = 180.dp, items = [PhotoA, PhotoB, PhotoC])
├── Item 3: TimelineRowUiItem(height = 195.dp, items = [PhotoD, PhotoE])
└── ...
```

---

#### 2. Layout Calculation Engine (`CalculateTimelineLayoutUseCase`)

Just like the web app's `calculateLayout` in `TimelineContainer.vue`, the math runs strictly off the UI thread (
`Dispatchers.Default`) when the window width, orientation, or density changes. Because Room acts as the Single Source of
Truth, the layout calculator receives slim, fully resolved projections directly (`TimelineMediaProjection`, marked
`@Immutable` and shared via `ImmutableList` across `TimelineViewModel` and `MediaViewerViewModel` so opening the viewer
never re-reads 50k rows from SQLite)—with `yearMonth` precomputed on write so month boundary detection is a simple
integer comparison with zero date parsing during layout.

`CalculateTimelineLayoutUseCase` supports two `TimelineGroupingMode`s:
* `BY_MONTH` (default for main timeline, device folders, date-sorted albums, People, Camera, Location): partitions
  consecutive `yearMonth` runs with `MonthHeaderUiItem`s, year marks, and row date labels. Callers (such as
  `AlbumRepository` for `DateAsc`/`DateDesc` albums, where the server sorts by UTC `sort_timestamp` rather than
  `year_month`) must ensure `yearMonth` runs are contiguous (e.g., sorting by `(yearMonth, sortTimestamp, id)`) before
  invoking `CalculateTimelineLayoutUseCase`, because non-contiguous runs of the same `yearMonth` would emit duplicate
  `header_$yearMonth` `LazyColumn` keys.
* `FLAT` (for relevance-ranked Search, manual/`added_*`-sorted albums, Storage Review): preserves input order in a
  single continuous section with rounded outer top/bottom corners, zero month headers, and a thumb-only scrubber.

To maximize Compose skipping and avoid recompositions during scroll or background syncs, mark UI models `@Immutable` and
back row item lists with `ImmutableList`:

```kotlin
enum class TimelineGroupingMode {
    BY_MONTH,
    FLAT,
}

@Immutable
sealed interface TimelineListItem {
    val id: String
    val yearMonth: Int
    val estimatedOffsetTopDp: Float
}

@Immutable
data class MonthHeaderUiItem(
    override val id: String,       // e.g. "header_202610"
    override val yearMonth: Int,
    val title: String,             // Pre-formatted off main thread, e.g. "October"
    val yearLabel: String?,        // null for the current year, matching web
    override val estimatedOffsetTopDp: Float
) : TimelineListItem

@Immutable
data class TimelineRowUiItem(
    override val id: String,       // Stable key from first item, e.g. "row_${items.first().id}"
    override val yearMonth: Int,   // Precomputed e.g. 202610
    val heightDp: Float,
    val items: ImmutableList<TimelineGridItemUiModel>,
    val isFirstOfSection: Boolean,
    val isLastOfSection: Boolean,
    val thumbnailTargetHeightPx: Int, // Ladder height selected in px (e.g. 240, 360, 480, 720)
    val dateLabel: String = "",    // Pre-formatted capture date of first item ("Today", "Sat, 24 Oct")
    override val estimatedOffsetTopDp: Float
) : TimelineListItem

@Immutable
data class TimelineGridItemUiModel(
    val id: String,
    val localContentUri: String?,
    val cloudId: String?,
    val isVideo: Boolean,
    val durationLabel: String?,    // Pre-formatted duration, e.g. "0:14"
    val hasThumbnails: Boolean,
    val widthDp: Float,            // Precomputed, pixel-snapped to prevent 1–2px right-edge gaps
    val syncStatus: SyncStatus
)
```

*Keep active upload progress and transient `QUEUED` / `HASHING` / `UPLOADING` / `UPLOADED_PENDING_SYNC` / `FAILED`
states (from `UploadQueueEntity`) in a separate Flow/map observed only by visible cells—never mutate `media_item` per
upload tick or start, so upload activity never re-triggers `CalculateTimelineLayoutUseCase` across 50k items.*

**Row Partitioning Algorithm:**

1. Target desired row height: `180.dp` on phone portrait, `240.dp` on tablet/landscape (`>= 600.dp` wide), scaled by
   user zoom settings.
2. Accumulate items into the current row:
   $$\text{targetWidth} = \sum (\text{aspectRatio}_i \times \text{desiredHeight}) + (N - 1) \times \text{gap}$$
3. When $\text{targetWidth} \ge \text{containerWidth}$:
   $$\text{scaleFactor} = \frac{\text{containerWidth} - \text{totalGaps}}{\sum (\text{aspectRatio}_i \times \text{desiredHeight})}$$
   $$\text{actualRowHeight} = \text{clamp}(\text{desiredHeight} \times \text{scaleFactor}, \; \text{minHeight}, \; \text{desiredHeight} \times 1.5)$$
4. Compute each item's snapped `widthDp` (`roundToInt` in pixels converted back to dp); assign any remaining 1–2 px on
   a full row to the last item so rows always end flush against the right edge.
5. Select `thumbnailTargetHeightPx` from the server ladder (`[144, 240, 360, 480, 720, 1080, 1440]`) using **actual
   rendered pixels (`rowHeightDp * density`)**, not `dp` (on `3x–4x` phones a `180.dp` row is `540–720 px`; picking by
   `dp` yields blurry `240p` thumbnails). Cap grid thumbnails at `720` (or `480` on low-RAM devices) to keep AVIF
   decoding fast.
6. Finalize the row, compute its cumulative vertical offset (`estimatedOffsetTopDp`, as well as on each
   `MonthHeaderUiItem`), and advance.
7. If a section (`yearMonth` run in `BY_MONTH`, or the whole list in `FLAT`) ends on an incomplete row, cap its scale
   factor to `1.0` so the last 1 or 2 items don't stretch into giant blocks.

---

#### 3. Unifying Local MediaStore + Cloud Protobuf: Dedicated Compact Sync & Room SSOT

Instead of the web app's anonymous ratio arrays and multi-stage month hydration, the mobile client uses a **Dedicated
Compact Protobuf Sync Endpoint** paired with **Room as the Single Source of Truth (SSOT)**. This guarantees full offline
capability and instant local-to-cloud reconciliation without UI placeholders.

**Tombstone Deletion Tracking & Backend Indexing:**

* Permanent deletions are recorded in a lightweight `deleted_media_item` (tombstone, populated by an `AFTER DELETE` db
  trigger) table with the purged IDs, `user_id`, and deletion timestamp. **Do not** add a foreign key with
  `ON DELETE CASCADE` on `deleted_media_item.user_id` referencing `app_user(id)`, because deleting a user cascades into
  `media_item` deletes whose `AFTER DELETE` trigger would try to insert rows for the deleted user (failing FK checks or
  causing unnecessary churn). Periodically prune old tombstones (e.g., >30–90 days) and fall back to a full sync if
  `since` is older than retention.
* Every backend write/update to `media_item` (including metadata re-ingest and bin/restore operations) explicitly sets
  `updated_at = now()`, so no `UPDATE` trigger is needed.
* Composite index `media_item (user_id, updated_at)` on Postgres keeps delta sync queries (`updated_at > since`) fast
  at 50k+ rows.
* `size_bytes` lives on `media_features` (`JOIN media_features mf ON mf.media_item_id = mi.id`), and
  `POST /api/upload/check-hashes` queries `media_item.hash` (which stores the full-file BLAKE3 lowercase hex digest and
  is indexed by `idx_media_item_user_hash`; because `media_item.hash` is not `UNIQUE` on the server, `check-hashes`
  returns all non-deleted matching `cloud_id`s per hash:
  `SELECT hash, array_agg(id ORDER BY created_at ASC) AS cloud_ids FROM media_item WHERE user_id = $1 AND deleted = false AND hash = ANY($2) GROUP BY hash`).

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                 Dedicated Compact Sync (Initial & Delta)                     │
│  • Remote: GET /api/timeline/sync?since=... (Compact Protobuf, gzip)         │
│    Payload: [id, sort_timestamp, tz_offset_min, ratio, is_video,             │
│              has_thumbnails, size_bytes]                                     │
│  • Computes `year_month` and writes in chunked batch inside one @Transaction │
└─────────────────────────────────────┬────────────────────────────────────────┘
                                      │
                                      ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│                 Room Database: Single Source of Truth (SSOT)                 │
│  • Houses local-only, cloud-only, and merged/synced items                    │
│  • Joined with `device_folder.backup_enabled` + `(year_month, sort_ts, id)`  │
│  • Stage 1 launch query: top 2 months (~20ms to LCP); Stage 2: full library  │
│  • Deduplication via zero-hash fast pass: size_bytes + ratio + tz-aligned ts │
│  • 100% offline-ready: entire timeline renders instantly from SQLite        │
└──────────────────────────────────────────────────────────────────────────────┘
```

**Concurrency Safety Overlap (`since`):**
If an `IngestMetadata` transaction starts at `T = 100` (setting `updated_at = now() = 100` in Postgres) and commits at
`T = 105`, while a mobile sync runs at `T = 102` and saves `sync_timestamp = 102`, the next delta sync
(`updated_at > 102`) would miss that item.
*Fix:* Subtract a small safety overlap from `since` (e.g., `since - 60_000L`, 60 seconds). Since upserts and
`deleted_ids` are idempotent in Room, overlapping by a minute costs almost nothing and eliminates missed concurrent
ingests.

##### Sync Protocol & Data Transfer

1. **Compact Timeline Protobuf (`mobile.proto` / `common.proto`):**
   ```protobuf
   message TimelineSyncResponse {
     // New or modified media items to be upserted into Room
     repeated CompactTimelineItem upserted = 1;
     // IDs of items moved to Bin/Trash or permanently purged via tombstones
     repeated string deleted_ids = 2;
     // Server timestamp (epoch ms) to persist and pass as `since` in the next sync request
     int64 sync_timestamp = 3;
     // True when `since` was omitted or older than tombstone retention (client must diff snapshot)
     bool is_full_snapshot = 4;
   }

   message CompactTimelineItem {
     string id = 1;                      // 10-char alphanumeric ID
     int64 sort_timestamp = 2;           // Epoch millis (UTC) for deterministic chronological sorting
     float ratio = 3;                    // width / height aspect ratio
     bool is_video = 4;
     bool has_thumbnails = 5;            // True if server pre-generated AVIF thumbnails are ready
     int64 size_bytes = 6;               // Used for instant, zero-hash MediaStore deduplication
     optional int32 duration_ms = 7;     // Video duration in milliseconds (if video)
     sint32 timezone_offset_minutes = 8; // Offset of taken_at_local vs sort_timestamp in minutes
   }
   ```
2. **Local Timezone Month Grouping (`year_month`):**
    * The web backend groups months by `month_id = date_trunc('month', taken_at_local)` (the wall-clock time where the
      photo was taken, not the viewer's current timezone) and sorts items inside each month by
      `sort_timestamp DESC, id DESC`.
    * On the server, `timezone_offset_minutes` is derived from the two `NOT NULL` columns in `media_item` so it always
      has a value even when `timezone_offset_seconds` is `NULL`:
      ```sql
      ROUND(
          EXTRACT(EPOCH FROM (taken_at_local - (sort_timestamp AT TIME ZONE 'UTC'))) / 60.0
      )::INT AS timezone_offset_minutes
      ```
      *(Sending `sint32 timezone_offset_minutes` adds only 2–3 bytes uncompressed and compresses to near zero under gzip
      since most photos in a library share 1–2 offsets; it also lets the viewer info sheet display true local capture
      time offline.)*
    * When writing to Room, precompute `year_month` (e.g., `202610` as an `Int`) and store it on `MediaEntity`:
        * **Cloud items (`CLOUD_ONLY` / `SYNCED`):** Derive `year_month` from
          `Instant.ofEpochMilli(sort_timestamp + timezone_offset_minutes * 60_000L)` in UTC.
        * **Local-only items (`LOCAL_ONLY`):** Derive `year_month` from `MediaStore.DATE_TAKEN` using
          `ZoneId.systemDefault()`. Once backed up and synced, the server's authoritative `year_month` and
          `timezone_offset_minutes` take over.
3. **Fast Timeline Room Query (Unified Backup Visibility, Slim Projection & Composite Index):**
    * In `AppDatabase` v5 (`MIGRATION_4_5`), per-folder visibility (`show_in_timeline`) and `is_visible_in_timeline`
      were unified directly into `device_folder.backup_enabled` so folders the user backs up are shown in the main
      timeline (alongside all `CLOUD_ONLY` and `SYNCED` items), while unbacked-up folders stay isolated in
      `DeviceFoldersScreen`.
    * **Design choice on `SELECT m.*` vs slim projection:** Query a slim `TimelineMediaProjection` rather than
      `SELECT m.*` so unused strings (`relative_path`, `bucket_name`, `blake3_hash`, etc.) stay out of the
      `CursorWindow`. Create a composite index `(year_month DESC, sort_timestamp DESC, id DESC)` on `media_item` and an
      index on `bucket_id` so SQLite scans `media_item` in timeline order with zero temp B-tree sort while probing
      `device_folder` by primary key:
      ```sql
      -- Stage 1 (Viewport fast path on cold start: top 2 months)
      SELECT m.id, m.cloud_id, m.local_content_uri, m.year_month, m.ratio, m.is_video,
             m.duration_ms, m.has_thumbnails, m.sync_status, m.sort_timestamp,
             m.timezone_offset_minutes
      FROM media_item m
      LEFT JOIN device_folder f ON f.bucket_id = m.bucket_id
      WHERE (m.bucket_id IS NULL OR f.backup_enabled = 1 OR m.sync_status = 'SYNCED')
        AND m.year_month >= COALESCE(
          (
            SELECT MIN(year_month) FROM (
              SELECT DISTINCT m2.year_month FROM media_item m2
              LEFT JOIN device_folder f2 ON f2.bucket_id = m2.bucket_id
              WHERE (m2.bucket_id IS NULL OR f2.backup_enabled = 1 OR m2.sync_status = 'SYNCED')
              ORDER BY m2.year_month DESC
              LIMIT 2
            )
          ),
          0
        )
      ORDER BY m.year_month DESC, m.sort_timestamp DESC, m.id DESC;

      -- Stage 2 (Full library layout)
      SELECT m.id, m.cloud_id, m.local_content_uri, m.year_month, m.ratio, m.is_video,
             m.duration_ms, m.has_thumbnails, m.sync_status, m.sort_timestamp,
             m.timezone_offset_minutes
      FROM media_item m
      LEFT JOIN device_folder f ON f.bucket_id = m.bucket_id
      WHERE (m.bucket_id IS NULL OR f.backup_enabled = 1 OR m.sync_status = 'SYNCED')
      ORDER BY m.year_month DESC, m.sort_timestamp DESC, m.id DESC;
      ```
    * Sorting by `year_month DESC` before `sort_timestamp DESC` guarantees contiguous month groups matching the
      backend—so cross-timezone travel around midnight on the 1st of a month never splits a month header into two
      sections.
4. **Local Folder Scope & Google Photos-Style "On This Device" Filtering:**
    * **Scan everything, filter via `device_folder.backup_enabled`:** `ScanLocalMediaUseCase` queries **all**
      non-pending, non-trashed `MediaStore` images and videos (`IS_PENDING = 0 AND IS_TRASHED = 0 AND SIZE > 0`) and
      records `bucketId`, `bucketName`, and `relativePath` on `MediaEntity`. On subsequent scans, `ScanWatermark`
      (keyed by `(dbVersion, mediaStoreVersion, access, zoneId, generation)`) skips unchanged scans completely or
      queries only rows with `GENERATION_MODIFIED > lastGeneration` plus a slim URI set diff for deletions. A
      lightweight `device_folder` Room table (`bucket_id`, `display_name`, `relative_path`, `backup_enabled`) stores
      folder preferences.
    * **Default folder rules (on first discovery of a `bucketId`):**
        * **Camera folders (`backupEnabled = true`):**
          `relativePath.startsWith("DCIM/", ignoreCase = true)` **excluding** screenshot/screen-recording folders
          (e.g., `!relativePath.startsWith("DCIM/Screenshots", ignoreCase = true)` and
          `!relativePath.startsWith("DCIM/Screen", ignoreCase = true)`). This automatically includes `DCIM/Camera/`
          and 3rd-party cameras under `DCIM/` (e.g. `DCIM/OpenCamera/`) while avoiding the Samsung/Xiaomi bug where
          `DCIM/Screenshots/` pollutes the camera roll.
        * **Other device folders (`backupEnabled = false`, unless "Back up all device folders" is enabled):**
          Everything else (`Pictures/Screenshots/`, `DCIM/Screenshots/`, `Download/`, `Pictures/WhatsApp/`, or
          3rd-party cameras saving outside `DCIM/`). These stay out of the main timeline and are never uploaded unless
          the user opts in.
    * **Web vs. Mobile parity:** Only backed-up/uploaded items ever reach the server, so non-backed-up screenshots and
      downloads never clutter the web timeline.
    * **Device Folders ("On this device") & Deduplication:** Drive the Device Folders overview from `device_folder` (
      joined with `media_item` where `bucket_id = device_folder.bucket_id`, so `CLOUD_ONLY` rows with
      `bucket_id IS NULL` never create a phantom folder), where users can toggle **Back up** per folder (enabling
      also shows `LOCAL_ONLY` items from that folder in the main timeline; disabling clears non-manual `QUEUED` rows for
      that bucket in `upload_queue`). Folder detail queries (`getTimelineByBucket(bucketId)`) must not filter on
      `backup_enabled = 1`, so hidden folders remain browsable inside their folder view. Crucially, **deduplication
      still runs across all scanned folders**, so if a user manually uploads a single screenshot via the viewer's
      "Back up" action, it links cleanly as `SYNCED`.
5. **Delta Syncing (`since` parameter):**
    * **Initial / Full Snapshot (`is_full_snapshot = true`):** Query `GET /api/timeline/sync` without `since`
      (or receive `is_full_snapshot = true` if `since` predates tombstone retention). Backend streams all non-deleted
      items (`deleted = false`, no tombstones). Room inserts them in chunked batches (to stay below SQLite's
      bind-parameter limit) inside a single `@Transaction` and stores `latestSyncTimestamp`. To clean up any missed
      server deletions when `is_full_snapshot == true`, diff `SELECT DISTINCT cloud_id FROM media_item WHERE cloud_id IS
      NOT NULL` (excluding any `cloud_id` linked via `check-hashes` in this pass) against `syncedCloudIds` in
      Kotlin—avoiding `NOT IN (:50kIds)` bind limits—and pass `staleCloudIds` (chunked in batches of ~500) through the
      same cloud-deletion transition used for `deleted_ids`.
    * **Subsequent Launches:** Query `GET /api/timeline/sync?since={latestSyncTimestamp - 60_000}`. Backend
      returns `upserted` (`deleted = false AND updated_at > since`) and `deleted_ids` unioning soft-deletes
      (`media_item WHERE deleted = true AND updated_at > since`) and hard-deletes (
      `deleted_media_item WHERE deleted_at > since`), or falls back to `is_full_snapshot = true` if `since` is older
      than tombstone retention.
    * To handle possible out-of-sync situations, do a full sync (without `?since`) periodically (e.g., weekly) and on
      pull-to-refresh.
6. **Room Invalidation & Coalescing:**
    * Always wrap sync and `MediaStore` batch updates in a single Room `@Transaction` (`withTransaction { ... }`) so
      Room emits one `Flow` invalidation per batch rather than per row.
    * Apply `.debounce(150)` on background Room timeline `Flow` emissions (after the initial Stage 1 emission, or
      `debounceAfterFirst(150)` in detail ViewModels such as `DeviceFolderDetailViewModel`) so overlapping `MediaStore`
      scans and sync batches coalesce into a single `CalculateTimelineLayoutUseCase` pass.

##### Two-Pass Local/Cloud Deduplication Strategy

To prevent cold-start battery drain and disk thrashing, **the mobile app never hashes local photos on startup**:

1. **Pass 1: Instant Fast-Pass (Zero Hashing, Timezone-Safe):**
    * Android `MediaStore.DATE_TAKEN` often differs from the server's `sort_timestamp` by exact timezone offsets (e.g.,
      naive EXIF `DateTimeOriginal` interpreted in the phone's current timezone vs. server GPS/fallback timezone, OEM
      QuickTime `creation_time` written in local time, or DST shifts).
    * Query `MediaStore` (filtering `IS_PENDING = 0 AND IS_TRASHED = 0 AND SIZE > 0`) for `_ID`, `WIDTH`, `HEIGHT`,
      `ORIENTATION`, `SIZE`, `DATE_TAKEN`, `DATE_MODIFIED`, `BUCKET_ID`, `BUCKET_DISPLAY_NAME`, and `RELATIVE_PATH`.
      **Swap `WIDTH` and `HEIGHT` when `ORIENTATION` is `90` or `270`** (backend `media_item` dimensions are already
      orientation-adjusted; `MediaStore` often reports raw sensor dimensions), and guard against `width <= 0` or
      `height <= 0` (falling back to `1f` so malformed metadata never produces `NaN`/`Infinity` aspect ratios).
    * Index `size_bytes` in Room (`@Index(value = ["size_bytes"])`) and query `CLOUD_ONLY` candidates by exact byte
      size:
      ```sql
      SELECT * FROM media_item
      WHERE size_bytes = :localFileSize
        AND sync_status = 'CLOUD_ONLY'
      ```
    * Match in Kotlin if **aspect ratio** matches (`abs(cloud.ratio - localRatio) < 0.02f`) AND **timestamp** satisfies
      either:
        * **Exact UTC match:** `diff < 2_000L` (covers sub-second truncation/rounding), OR
        * **Timezone-aligned match:** `diff <= 24 * 3_600_000L` and `diff` falls within `±2_000L` of a 15-minute
          (`900_000L`) boundary (covers all full-hour offsets plus `:30` / `:45` timezones):
          ```kotlin
          val diff = abs(cloud.sortTimestamp - localDateTakenMs)
          val stepMs = 900_000L
          val remainder = diff % stepMs
          val timestampMatches = diff < 2_000L || (
              diff <= 24 * 3_600_000L &&
                  (remainder < 2_000L || stepMs - remainder < 2_000L)
          )
          ```
    * Filtering on `sync_status = 'CLOUD_ONLY'` prevents two identical local copies from matching the same `cloudId`
      without a hash check. A match immediately links `localContentUri` to `cloudId` and marks `syncStatus = SYNCED`
      with zero disk I/O.
2. **Pass 2: On-Demand Crypto Verification (Deferred to Backup/Upload):**
    * For local items that did *not* match in Pass 1 (including duplicate local copies of an already-`SYNCED` file, or
      rare cases where `size_bytes` + `ratio` matched a `CLOUD_ONLY` item whose timestamp differed by >24h due to a web
      date edit or missing `DATE_TAKEN`), the BLAKE3 hash (lowercase hex) is calculated **only when staged for backup**
      (or lazily for those rare size-collision candidates), matching `media_item.hash` on the backend.
    * Before streaming bytes, a pre-upload check (`POST /api/upload/check-hashes`, chunked in batches of ~500 hashes)
      queries the backend with the BLAKE3 hash and receives all non-deleted matching `cloud_id`s (`cloud_ids`). If
      non-empty, the upload is skipped, and Room prefers merging into an unlinked `CLOUD_ONLY` row matching one of the
      returned `cloud_ids` or otherwise links the local row to the first `cloud_id` as `SYNCED`.

##### TIPS

`DATE_TAKEN` can be `NULL` or `0`: Screenshots, WhatsApp media, and downloaded images often lack `DATE_TAKEN` in
`MediaStore`. Fall back to `DATE_MODIFIED * 1000L` (note: `DATE_ADDED` and `DATE_MODIFIED` are in **seconds**, whereas
`DATE_TAKEN` is in **milliseconds**!).

##### How `MediaEntity` handles primary keys, duplicate local copies, and state transitions

Keep a **single `media_item` table** (preserving the sorted index query with zero union overhead) with:

* An immutable surrogate primary key `id` (e.g., `"local_<mediaStoreId>"` for local rows, `"cloud_<cloudId>"` for
  `CLOUD_ONLY` rows) so Compose keys and `ORDER BY year_month DESC, sort_timestamp DESC, id DESC` tie-breakers never
  jump during status transitions.
* `@Index(value = ["local_content_uri"], unique = true)` — one row per local file URI.
* `@Index(value = ["cloud_id"], unique = false)` — **non-unique** so secondary local copies (e.g., the same photo in
  `DCIM/Camera/` and `Download/`) resolved via Pass 2 `check-hashes` can also store `cloudId` and `syncStatus = SYNCED`
  without throwing `SQLiteConstraintException`, preventing infinite re-hash/re-upload loops while letting
  `DeviceFoldersScreen` and `"Free up space"` recognize all local copies as backed up.
* `autoBackupSuppressed: Boolean` (default `false`) — prevents items deleted from the server from being immediately
  re-uploaded when auto-backup is active for their folder.

> **Duplicate Local Copies Policy:** If a user keeps duplicate local files in two folders that are both backed up (both
> rows linked as `SYNCED` to the same `cloud_id`), showing both in the main timeline is **intentional**. Rather than
> hiding secondary local copies per `cloud_id` in Room, a future generic duplicate-photo removal tool will scan and
> clean up duplicates across the user's entire library.

Handle all state transitions inside Room `@Transaction`s:

1. **Local item gets backed up → Cloud sync arrives (`SyncTimelineUseCase`):**
   `LOCAL_ONLY` (`local_1234`) is uploaded via TUS (with its `blake3Hash` already computed) and marked
   `UPLOADED_PENDING_SYNC` in `upload_queue`. When `SyncTimelineUseCase` runs, it first fetches
   `GET /api/timeline/sync?since=...`; if any `UPLOADED_PENDING_SYNC` rows exist in `upload_queue`, it then queries
   `POST /api/upload/check-hashes` with their BLAKE3 hashes (outside the Room transaction, even if the timeline delta
   itself had `upsertedCount == 0 && deletedIdsCount == 0`)—ensuring `check-hashes` sees `deleted = false` post-delta
   and catching files without EXIF dates (e.g. screenshots/WhatsApp where `MediaStore.DATE_MODIFIED` differs from server
   `sort_timestamp` by `> 24h`) cleanly instead of spawning duplicate `CLOUD_ONLY` rows. If `check-hashes` itself fails
   with a transient error, still commit `syncResponse` without incrementing `syncPassesSinceUpload`. Inside the single
   Room `@Transaction`, apply in order:
   (1) deletions (`deleted_ids` or full-snapshot `staleCloudIds`, excluding any `cloudId`s returned by `check-hashes` in
   this pass),
   (2) `syncResponse.upserted` (Pass 1 deduplication + `CLOUD_ONLY`/`SYNCED` upserts),
   (3) `PassTwoReconciler` (rule #2 below, reading fresh post-step-2 rows so it finds any `CLOUD_ONLY` row created in
   step 2 and skips rows already linked by Pass 1), and
   (4) `upload_queue` cleanup & aging: explicitly delete `reconciledMediaIds`, prune queue rows whose `media_item` is
   missing or no longer `LOCAL_ONLY` (e.g., `SYNCED` via Pass 1 or reverted to `CLOUD_ONLY`), and mark remaining
   unmatched `UPLOADED_PENDING_SYNC` rows as `FAILED` only once **both** a minimum age (e.g. `>= 60 min`, or `24h` max
   age) **and** `>= 5` successful sync passes (with successful `check-hashes`) have elapsed without matching—so rapid
   back-to-back syncs never fail active server `IngestMetadata` jobs.
2. **Pass 2 `check-hashes` returns matching `cloud_ids` (`[c1, c2, ...]`):**
    * **First, check for an unlinked `CLOUD_ONLY` row:** Query
      `SELECT * FROM media_item WHERE cloud_id IN (:cloudIds) AND sync_status = 'CLOUD_ONLY' LIMIT 1`. If found, merge
      the `LOCAL_ONLY` row into that `CLOUD_ONLY` row (copy `localContentUri`, `bucketId`, `bucketName`, `relativePath`,
      `blake3Hash` onto it, flip `syncStatus = SYNCED`, clear `autoBackupSuppressed = false`, `DELETE` the old
      `LOCAL_ONLY` row, and call `mediaRefreshCoordinator.onItemIdRedirected(localRow.id, mergedRow.id)` right before
      commit—with rollback cleanup if the transaction throws—so an open `MediaViewerScreen` stays anchored without
      racing `TimelineProjectionStore` or leaving `mergedRow.id` locked in `mutatingMediaIds`).
    * **Otherwise (all matching `cloudIds` are already `SYNCED`, or not yet synced into Room):** Pick
      `cloudId = cloudIds.first()`, link `cloudId`, clear `autoBackupSuppressed = false`, store `blake3Hash`, and set
      `syncStatus = SYNCED` (intentionally remaining visible in the main timeline and eligible for `"Free up space"`).
3. **Server updates a cloud item (`SyncTimelineUseCase`):**
   Update `has_thumbnails`, `sort_timestamp`, `timezone_offset_minutes`, `year_month`, `ratio`, `is_video`,
   `duration_ms`, and `size_bytes` across all rows matching `cloud_id = :cloudId` (updates the primary row and any
   linked sibling copies).
4. **Cloud item deleted (`deleted_ids` or full-snapshot `staleCloudIds` contains `a1B2c3D4e5`, or user selects "Delete
   from Server"):**
   Do **not** blindly `DELETE FROM media_item WHERE cloud_id IN (:deletedIds)`! For every row
   `WHERE cloud_id = :cloudId`:
    * If `local_content_uri == null` → `DELETE` the row.
    * If `local_content_uri != null` → flip `syncStatus = LOCAL_ONLY`, `cloudId = null`, and
      **`autoBackupSuppressed = true`** (its main-timeline visibility now follows `device_folder.backup_enabled`).
      Without `autoBackupSuppressed`, `EnqueueBackupUseCase` would immediately treat the item as an unbacked-up
      `LOCAL_ONLY` file and re-upload it on the next pass. Clear `autoBackupSuppressed = false` only if the user
      explicitly triggers a manual upload/back up for that item.
5. **Local file deleted from device (`ScanLocalMediaUseCase` or "Free up space"):**
   **Permission & empty-cursor guard:** `ScanLocalMediaUseCase` must only treat omission from the `MediaStore` cursor as
   device deletion for a media type when full access is granted (`READ_MEDIA_IMAGES` for images, `READ_MEDIA_VIDEO` for
   videos), and must abort deletion reconciliation if `MediaStore` returns 0 rows while Room has local rows. Under
   `READ_MEDIA_VISUAL_USER_SELECTED` (partial access), skip cursor-omission cleanup—only run this transition on
   explicit app deletion (`MediaStore.createDeleteRequest`) or when probing a URI throws `FileNotFoundException` (never
   `SecurityException`, which only indicates temporary grant revocation). For each confirmed removed local row:
    * If `cloud_id == null` → `DELETE` the row.
    * If `cloud_id != null` and **another row** with the same `cloud_id` exists → `DELETE` only this row.
    * If `cloud_id != null` and **no other row** with the same `cloud_id` exists → flip to `syncStatus = CLOUD_ONLY`,
      `localContentUri = null`, `bucketId = null`, `bucketName = null`, `relativePath = null`.

##### Auth, Network & Connectivity Tips

* **Concurrent 401 refresh lock:**
  `server/config/settings.yaml` sets `access_token_expiry_minutes: 30` and `20251004204735_init.sql` stores hashed
  `refresh_token` selectors/verifiers (token rotation). If parallel requests (e.g., timeline sync + Coil thumbnail
  fetches) hit `401` when the 30-minute cookie expires, an unsynchronized OkHttp `Authenticator` will send concurrent
  `/api/auth/refresh` calls—the first rotates the token and the rest fail and log the user out.
    * **Fix:**
        1. Guard `/api/auth/refresh` in your OkHttp `Authenticator` with a `synchronized` / `Mutex` block.
        2. Inside the lock, compare the `access_token` cookie on `response.request` against the latest `access_token`
           currently in `CookieJar`; if it already changed, skip calling refresh and retry the request with the updated
           cookie.
        3. Return `null` immediately if the failing path is `/api/auth/refresh` or `/api/auth/login` (and cap retries
           via `responseCount(response) >= 2`) to prevent infinite 401 loops.
    * Keep `api.rate_limiting` (`req_per_second: 6, burst_size: 10`) in mind for `auth_public_router`—never spam
      `/api/auth/login` or `/api/auth/refresh`.
* **Cookie `Secure` flag & custom URLs:**
  `server/config/settings.yaml` uses `cookie_secure: false` in local dev and `true` behind production HTTPS. Ensure
  `PersistentCookieJar` respects `Secure`, `Domain`, and `Path` attributes properly when the user configures a custom
  server URL (including ports).
* **Thumbnail concurrency:**
  Raise OkHttp's `dispatcher.maxRequestsPerHost` from the default `5` to `12–16` so visible cloud thumbnails load in
  parallel rather than queuing in batches of 5 (`/thumbnails` is static and not rate-limited by `auth_public_router`).
* **Dynamic Server URL & API 37 Cleartext Policy:**
  Since `AuthScreen` lets the user input a server URL, rewrite `request.url` in `DynamicBaseUrlInterceptor` from the
  persisted server URL rather than hardcoding Retrofit's `baseUrl`. Because Android 17 (API 37) deprecates
  `android:usesCleartextTraffic`, keep an explicit `network_security_config.xml` for local `http://` LAN/emulator dev
  testing.
* **Connectivity & Sync Status Indicator (`NetworkMonitor`):**
  Observe connectivity via `ConnectivityManager.NetworkCallback` alongside a `SyncState` (`IDLE`, `SYNCING`, `OFFLINE`,
  `SERVER_UNREACHABLE`, `ERROR`). Do not surface transient network errors as fatal errors when offline; display a
  subtle status indicator in the UI instead, since local Room + `MediaStore` items remain fully browsable offline.

##### Non-Initial App Launch Flow (Optimized for LCP):

* **T = 0ms (Stage 1 — Fast Viewport LCP):** Query only the top 2 `year_month`s from Room using the timeline query,
  compute their rows on `Dispatchers.Default`, and emit immediately (~15–30ms). `LazyColumn` renders the first
  screenful and Coil starts decoding visible thumbnails right away—never block launch on `/api/auth/me` or network
  sync.
* **T + ~20ms (Stage 2 — Full Timeline):** Read the slim projection for the full library from Room, partition all rows +
  build `TimelineLayoutIndex` on `Dispatchers.Default`, and emit (debounced after Stage 1). Because Stage 1 ended on a
  clean `year_month` boundary, the visible rows remain identical with zero layout jump.
* **T + ~150ms:** Background delta sync calls `GET /api/timeline/sync?since=...` (if online). Any cloud changes are
  committed to Room in a single transaction, triggering a debounced layout update.
* **T + 500ms (`STARTUP_SCAN_DELAY_MS` on bootstrapped launches):** `MediaStore` scan reconciles new (and, when full
  permissions are granted, deleted) local photos via `ScanWatermark` (skipping unchanged generations or running an
  incremental `GENERATION_MODIFIED` scan) without competing with the first rendered frame and initial thumbnail decodes.

---

#### 4. Instant Fast-Scrubbing with Variable Row Heights & Viewer Scroll Sync

Because each row has a slightly different height, native scroll thumbs can jitter. Solve this with a **Layout Index**:

```kotlin
@Immutable
class TimelineLayoutIndex(
    val rows: ImmutableList<TimelineListItem> = persistentListOf(),
    val totalHeightDp: Float = 0f,
    val headerHeightDp: Float = 0f,
    val monthOffsets: Map<Int, Int> = emptyMap(), // yearMonth (e.g. 202610) -> LazyColumn row index
    val monthLabels: Map<Int, String> = emptyMap(),
    val itemOffsets: Map<String, Int> = emptyMap(), // mediaId -> LazyColumn row index
    val yearFractions: ImmutableList<TimelineYearMark> = persistentListOf(),
    val groupingMode: TimelineGroupingMode = TimelineGroupingMode.BY_MONTH,
) {
    val supportsDateLabels: Boolean get() = groupingMode == TimelineGroupingMode.BY_MONTH

    fun findRowIndexAtOffsetDp(offsetDp: Float): Int {
        // Binary search rows and headers by estimatedOffsetTopDp: O(log N)
        ...
    }

    fun findRowIndexForMedia(mediaId: String): Int? = itemOffsets[mediaId]

    fun scrubberLabelAt(index: Int): String? =
        if (groupingMode == TimelineGroupingMode.BY_MONTH) monthLabelAt(index) else null
}
```

**Fast-Scrubbing FPS, Viewer Sync & Gesture Rules:**

* **Instant jumps, leading headers & smooth thumb tracking:** Always use
  `lazyListState.requestScrollToItem(index, withinRowOffsetPx)` while dragging `TimelineScrubber`—never
  `animateScrollToItem`. When a screen passes a `leadingContent` slot to `JustifiedMediaGrid`, `TimelineScrubber`
  accounts for `leadingItemCount` (`0` or `1`) and `leadingContentHeightDp` when computing `maxScrollDp`, thumb
  fraction (`(leadingContentHeightDp + rows[gridIndex].estimatedOffsetTopDp + itemScrollDp) / maxScrollDp`), year mark
  offsets (`leadingFractionOffset`), and target scroll indices. In `TimelineGroupingMode.FLAT`, `TimelineScrubber`
  automatically runs in thumb-only mode without month tooltips or year pills.
* **Image request gating while scrubbing (`isScrubbing`):** Mirroring `isScrollingFast` in `TimelineContainer.vue`,
  while the user is actively dragging the scrubber rapidly, restrict Coil to `memoryCache`/`diskCache` `READ_ONLY`
  (with `networkCachePolicy(CachePolicy.DISABLED)`) and resume full loading once scrubbing pauses (~80ms) or lifts.
  This prevents transient rows from flooding OkHttp, `MediaStore`, and `LibavifDecoder` with dozens of cancelled
  requests per second.
* **Viewer-to-Timeline Scroll Sync (on idle settle, avoiding dismiss frame hitches):** Do **not** scroll
  `TimelineScreen`'s
  `LazyColumn` on every swipe while rapidly flicking through `MediaViewerScreen` (which would force offscreen grid
  composition and thumbnail fetches behind the viewer), and do **not** trigger `listState.scrollToItem(index)` on frame
  1
  of a swipe-down dismiss (which forces synchronous `LazyColumn` layout and `MediaStore` IPC right under the user's
  drag finger). Instead, check `layoutIndex.findRowIndexForMedia(activeMediaId)` ~250ms after `settledPage` pauses and,
  if offscreen, silently call `listState.scrollToMediaIfNeeded(activeMediaId, layout, leadingItemCount)` while the
  viewer is idle—so `LazyLayoutCacheWindow` and shared-element bounds are already prepared before dismiss starts. If the
  user swipes and immediately dismisses mid-fling before the settle sync ran, fall back to a scale-to-center + fade
  dismiss and jump `listState.scrollToMediaIfNeeded(...)` as dismiss settles.
* **Edge-to-edge & gesture navigation safety (API 37):** Apply `Modifier.systemGestureExclusion()` on the right-edge
  scrubber handle so vertical scrubbing doesn't trigger Android's predictive back gesture, and pass
  `WindowInsets.statusBars` / `navigationBars` into `JustifiedMediaGrid`'s `contentPadding` and scrubber vertical
  bounds.