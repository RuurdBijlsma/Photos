## Phase 14: Daily Card Notifications

- [ ] **Notification preferences & channel:**
    - Add a **Daily Card Notifications** frequency preference (`Off`, `Daily`, `Every few days`, `Weekly`) in DataStore.
    - Create a dedicated notification channel and request the runtime `POST_NOTIFICATIONS` permission (declared in
      `AndroidManifest.xml`, required at runtime on Android 13+ / `minSdk = 35`) when enabling Daily Card
      Notifications in settings, degrading gracefully if denied.
- [ ] **Background notification worker (`WorkManager`):**
    - Schedule periodic `WorkManager` job matching the user's frequency setting to read today's cards (from Phase 12's
      Room cache or `GET /api/daily-cards?date=today`, safe against cross-device theft thanks to Phase 12's `card_date`
      server fix).
    - Pick a highlight card (`on_this_day` → `cluster` → `person_through_the_years` → `estimatr`), load its
      `thumbnailMediaItemId` bitmap via Coil/OkHttp, and post a rich `BigPictureStyle` notification (e.g.,
      `"On this day · 1 year ago"`, cluster title `"Exploring ancient ruins"`, or `"Location Estimatr"`).
- [ ] **Deep link handling (`MainActivity.kt`, `AuthenticatedSession.kt`):**
    - Tapping a notification opens `MainActivity` with the target `cardId` and navigates straight into
      `DailyViewerRoute(cardId)` (looking up the card from Phase 12's Room `daily_card` cache so cold-start launches
      work cleanly, and falling back gracefully if the user is signed out or the card expired).