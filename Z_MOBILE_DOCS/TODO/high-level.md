Features yet to be implemented:

* zoom to pinch timeline scale (go to squares when zoomed out):
  * small squares
  * normal squares
  * justified small
  * justified big
* search
  * search by date & relevancy
  * search filters, same as web
    * start & end datetime
    * people
    * country
    * media type
    * exclude query
* explore
* map
* map in media viewer media info bottom sheet
* explore
  * explore page has similar content as web frontend
* add to collections pages:
  * bin
  * cameras
  * people
* settings page
* daily cards
  * In timeline
  * daily cards viewer
  * location estimatr game

---

dont implement

* dynamic theme engine - it's good as is
* pets, we dont support pets :(


General note:
* Reuse `JustifiedMediaGrid` and the same `SimpleTimelineItem` Room-hydration mapper across future collection pages:
    * **Chronological collections (`People`, `Camera`, `Location` / `Explore`, date-sorted `Map` selections):** Use
      `TimelineGroupingMode.BY_MONTH` with the year/month scrubber and `FloatingDatePillOverlay`.
    * **Non-chronological collections (`Search` relevance ranking, `StorageReview` size/quality ranking):** Use
      `TimelineGroupingMode.FLAT` so server ordering is preserved with a single rounded grid block and thumb-only
      scrubber (plus `isScrubbing` Coil cache gating).