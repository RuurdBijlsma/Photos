## Phase 11: Explore & Collections Places

*(Uploaded & processed server items only.)*

- [ ] **Visited Places (`Collections → Places`, `GET /api/explore/locations`,
  `GET /api/explore/locations/{locationKey}`):**
    - Move `VisitedLocation`, `LocationMediaItem`, and `LocationDetailsResponse` into `common.proto`.
    - Add `optional int64 sort_timestamp` and `optional sint32 timezone_offset_minutes` to `LocationMediaItem` and
      populate both in `server/.../api/explore/locations.rs::get_location`. Sort results newest-first
      `(yearMonth, sortTimestamp, id) DESC` (confirming whether updating `locations.rs`'s `ORDER BY m.sort_timestamp,
      m.id` to `DESC` is also desired for Web's `LocationView.vue`, or sorting client-side) so location grids support
      `BY_MONTH` grouping, date scrubbing, and offline viewer titles.
    - Render the **Visited Places** carousel/overview under `Collections → Places` (after the Map entry card; note
      `get_visited_places` shuffles results with `fastrand::shuffle`, so treat it as a discovery strip rather than a
      deterministically ordered paginated list). If adding a dedicated "View all" Visited Places overview screen, reuse
      `CollectionOverviewComponents` (`Style_and_Layout.md §6.8`: clean top bar + inline search, sort/direction
      dropdown, grid/list toggle, frameless `16.dp` 2-column grid / `64.dp` list rows, and `480`/`240` server ladder
      thumbnail heights).
    - Build `LocationDetailScreen` (`LocationDetailRoute(locationKey)`) matching `LocationView.vue`:
        - Top header combining a MapLibre map of photo dots in the area with overlaid location title, clickable
          higher-admin context links (`admin1:<UPPER_COUNTRY>:<name>`, `country:<UPPER_COUNTRY>`), and item count.
        - Detect place scope via `locationKey.startsWith("place:") || locationKey.all { it.isDigit() }` (matching
          `LocationScope::parse`, rather than `LocationView.vue`'s `!includes(':')`). Tapping a dot on the map maps
          numeric `LocationMediaItem.location_id` to `place:<id>` and zooms/navigates directly into that sub-location's
          `LocationDetailRoute` (e.g., tapping a dot in Lelystad while viewing Flevoland navigates to Lelystad).
        - Below the header: `JustifiedMediaGrid` (`BY_MONTH`), `SelectionChrome`, and
          `ViewerSource.Location(locationKey)`.
- [ ] **Explore tab (`MainDestination.EXPLORE`):**
    - Build **Activity Histograms** (`GET /api/explore/histograms`: hour of day, day of week, week of year charts).
    - Add `ratio`, `sort_timestamp`, and `timezone_offset_minutes` to `ExploreMediaItem`
      (`server/.../api/explore/interfaces.rs` & `service.rs::get_explore_table`) so items returned by
      `GET /api/explore/table` can hydrate `TimelineMediaProjection` and size `HeroImageOverlay` cleanly.
    - Build a mobile-friendly **Explore Browser** (`GET /api/explore/table`): sortable card/list browser with sort
      chips (temperature, wind, precipitation, ISO, aperture, focal length, altitude, file size) where tapping an item
      opens `MediaViewerScreen` (`ViewerSource.Explore`, using `TimelineGroupingMode.FLAT` to preserve metric sort
      order).
    - Include an entry card to **Map** (`MapRoute`) (adding the **Endless Location Estimatr** entry card in Phase 13
      once Estimatr is implemented).