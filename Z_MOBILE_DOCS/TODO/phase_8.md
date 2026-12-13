## Phase 8: Collections — People

*(Uploaded & processed server items only.)*

- [ ] **Collections tab updates (`CollectionsTabContent.kt`):**
    - Rename `"People and pets"` placeholder to `"People"`.
    - Add a horizontal `LazyRow` carousel of people (`PersonInfo` face thumbnails, names, `"View all"` → `PeopleRoute`).
- [ ] **Backend enrichment (`GET /api/photos/{id}/item`):**
    - Move `PersonInfo`, `ListPeopleResponse`, `FullPersonMediaResponse` into `common.proto`.
    - Enrich `MediaItemWithAlbums` / `get_full_item_handler` with recognized **people** in the photo (`id`, `name`,
      `face_thumb_id`) so `MediaInfoPanel` can display clickable person chips that open `PersonDetailRoute`, and add
      `clear()` / `invalidateAll()` on `MediaDetailsRepository` to call after person rename, merge, or unmerge so
      cached `/item` details never show stale names or IDs.
    - Fix `PersonStore::list_by_user_id` / `find_by_id` to exclude soft-deleted media inside the `LEFT JOIN ... ON`
      clauses (`va.deleted = false` and `LEFT JOIN media_item mi ON va.media_item_id = mi.id AND mi.deleted = false`,
      counting `COUNT(DISTINCT mi.id)`) so `PersonInfo.photo_count` matches `get_person_media_items` without dropping
      people from the `LEFT JOIN`.
- [ ] **People overview (`PeopleRoute`, `GET /api/people`):**
    - Sort and group matching `PeopleLibrary.vue`: **Named** people first (no section header), then **Unnamed** section,
      sorted by `photo_count DESC` within each.
    - Support inline/dialog naming (`PATCH /api/people/{id}`).
    - Support **long-press + drag-and-drop** onto another person card to merge (`POST /api/people/{id}/merge`, prompting
      for a name first if both groups are unnamed, and handling Compose `LazyGrid` scroll anchoring carefully during
      drag).
- [ ] **Person detail (`PersonDetailRoute(personId)`, `GET /api/people/{id}`):**
    - Header with circular face avatar, name + edit button (`PATCH /api/people/{id}`), photo count, subcluster face
      avatars (tap to set `face_thumb_id` cover), and **Separate merged people** (`POST /api/people/{id}/unmerge`).
    - *Documented limitation:* `unmerge` splits **all** merged clusters on that person back out at once (matching web
      `PersonView.vue`), not individual clusters.
    - Body using `JustifiedMediaGrid` (`BY_MONTH`, sorting `PersonStore::get_person_media_items` client-side by
      `(yearMonth, sortTimestamp, id) DESC` since the server orders only by `sort_timestamp DESC`), `SelectionChrome`,
      and `ViewerSource.Person(personId)`.