## Phase 12: Daily Cards & Collection Slideshow Viewer

*(Uploaded & processed server items only.)*

- [ ] **Backend consistency fix (`daily_cards/service.rs` & `generate_daily_cards.rs`):**
    - Currently `get_daily_cards` sets `shown = true` while leaving `card_date = NULL` on dateless cards (`cluster`,
      `person_through_the_years`, `estimatr`), meaning the first client or background worker to call
      `GET /api/daily-cards` hides those cards from other devices.
    - Update `get_daily_cards` to claim dateless cards with `FOR UPDATE SKIP LOCKED` (or an atomic `UPDATE ... WHERE id
      IN (SELECT ... FOR UPDATE SKIP LOCKED) RETURNING ...`) stamping `card_date = target_date, shown = true` (and
      reflecting the stamped `card_date` on `DailyCardResponse`), and skip picking additional dateless cards for any
      `card_type` that already has cards assigned to `target_date` (noting that if a dateless `card_type` rolls `false`
      on `chance`, a subsequent call will re-roll, and `FOR UPDATE SKIP LOCKED` prevents concurrent Web/Android/worker
      requests from double-claiming). Nightly cleanup (`DELETE ... WHERE card_date < today`) continues to purge old days
      while keeping Web, Android foreground, and Android notification checks consistent.
- [ ] **Room Daily Cards cache (`daily_card` table):**
    - Cache `GET /api/daily-cards?date=YYYY-MM-DD` in Room by date (mirroring `web/.../dailyCardStore.ts`), cleaning
      expired dates and calling `POST /api/daily-cards/validate-media` when online to filter out deleted items.
- [ ] **Timeline Daily Cards carousel (`TimelineScreen.kt`, `Style_and_Layout.md §6.3`):**
    - Render a horizontal `LazyRow` at the top of `TimelineScreen` above the first month header for `on_this_day`,
      `cluster`, `person_through_the_years`, and `estimatr` cards (**without** a `×` dismiss button), resolving
      `thumbnailMediaItemId`'s `hasThumbnails` from Room / embedded `payload` items (or `/api/photos/{id}/thumbnail`
      fallback, since `DailyCardResponse` omits `hasThumbnails`).
- [ ] **Full-screen Daily Collection Viewer (`DailyViewerRoute(cardId)`):**
    - Story-style full-screen slideshow for `on_this_day`, `cluster`, and `person_through_the_years` cards: segmented
      top progress bars, tap left/right to navigate, hold/tap to pause, smooth video playback, and an expandable
      collection grid below.
    - Add an **Info** button on the slideshow chrome that pauses playback and opens `MediaInfoPanel` inside a
      `ModalBottomSheet` (fetching details via `MediaDetailsRepository`).