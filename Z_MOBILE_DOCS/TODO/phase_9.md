## Phase 9: Search, Filters & Find Similar Images

*(Uploaded & processed server items only; `LOCAL_ONLY` and unanalyzed items are excluded.)*

- [ ] **Move search protos to `common.proto`:**
    - Move `SearchResponse`, `SuggestionType`, `SearchSuggestion`, `SearchSuggestionsResponse` into `common.proto`.
- [ ] **Wire `MainDestination.SEARCH` (`GET /api/search`, `/api/search/suggestions`, `/api/search/suggestions/random`,
  `/api/search/params`):**
    - Search bar with live autocomplete suggestions (`SEARCH`, `ALBUM`, `PERSON`, `LOCATION`) and random suggestion
      placeholder hint (`GET /api/search/suggestions/random`).
    - **Navigation rule:** Tapping an `ALBUM`, `PERSON`, or `LOCATION` suggestion navigates directly to
      `AlbumDetailRoute`, `PersonDetailRoute`, or `LocationDetailRoute` (note: `LocationDetailRoute` is introduced in
      Phase 11, so either build/stub `LocationDetailRoute` early or fall back to executing text search for `LOCATION`
      suggestions until Phase 11 lands; also consider filtering `va.deleted = false` in `get_search_suggestions`'s
      `PERSON`/`OBJECT` CTEs); tapping a `SEARCH` suggestion or submitting from the keyboard always executes
      `GET /api/search` with that query text (even if it matches a person/album/location name).
    - Sort mode toggle between **Relevancy** (`TimelineGroupingMode.FLAT`) and **Date**
      (`TimelineGroupingMode.BY_MONTH`, sorting accumulated items contiguously by `(yearMonth, sortTimestamp, id) DESC`
      using the `sort_timestamp` & `timezone_offset_minutes` fields already populated by `search_variants.rs`).
    - Paginate results (`limit`/`offset`, noting `basic_search_media` defaults to `100` / max `1000` and
      `advanced_search_media` / `filter_only_search_media` / `search_by_media_items` default to `100` / max `500`; for
      `BY_MONTH`, re-sort the accumulated list client-side or request up to `500` so page boundaries never split a
      month).
- [ ] **Search filters (Web parity via `GET /api/search/params`):**
    - Filter sheet / chips for:
        - **Start & end datetime** range picker
        - **People** multi-select + `allFacesRequired` toggle
        - **Country** multi-select
        - **Media type** (`All`, `Photo`, `Video`, `Panorama`)
        - **Exclude query** (`negativeQuery`)
- [ ] **Find similar images (`GET /api/search/media-items/{mediaItemIds}`):**
    - Add **"Find similar images"** to `MediaViewerScreen`'s top-right `⋮` menu (for cloud-backed items with
      `hasThumbnails == true`, matching web's proxy for analysis completion) and `SelectionChrome` multi-select action
      row, launching `Search` pre-seeded in similarity mode (`mode = similar`, `ids = ...`) against
      `/api/search/media-items/{media_item_ids}` with filter/sort support. Handle HTTP `500`/missing-embedding failures
      gracefully (and optionally return `400`/`404` or empty results on the server when `visual_analysis` embeddings
      aren't ready yet).
- [ ] **Viewer & multi-select integration:**
    - Open search and find-similar results in `MediaViewerScreen` (`ViewerSource.Search`) with full `SelectionChrome`
      actions (Share, Add to album, Bin, Find similar).