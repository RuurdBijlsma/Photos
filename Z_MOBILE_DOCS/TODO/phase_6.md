### Phase 6+: Search, Map, People, Camera & Explore Grids

* Reuse `JustifiedMediaGrid` and the same `SimpleTimelineItem` Room-hydration mapper across future collection pages:
    * **Chronological collections (`People`, `Camera`, `Location` / `Explore`, date-sorted `Map` selections):** Use
      `TimelineGroupingMode.BY_MONTH` with the year/month scrubber and `FloatingDatePillOverlay`.
    * **Non-chronological collections (`Search` relevance ranking, `StorageReview` size/quality ranking):** Use
      `TimelineGroupingMode.FLAT` so server ordering is preserved with a single rounded grid block and thumb-only
      scrubber (plus `isScrubbing` Coil cache gating).