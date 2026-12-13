## Phase 13: Location Estimatr (Daily Card & Endless Mode)

- [ ] **Backend shared round generator & endless endpoint (`common_services`, `api/routes/daily_cards`):**
    - Extract the round-selection logic (10 km home exclusion zone from `most_frequent_location`, `total_area_sq_km`
      scoring area, random geotagged media SQL) out of `LocationEstimatrCardGenerator` (`estimatr_card.rs`) into
      `common_services`.
    - Add an endless round-generator endpoint (e.g., `GET /api/daily-cards/estimatr/rounds?count=5`) so Endless mode
      works cleanly on both Android and Web while client apps keep round/score state locally.
- [ ] **Location Estimatr UI (`LocationEstimatrScreen`):**
    - Support both daily `estimatr` cards (`DailyViewerRoute`) and **Endless Location Estimatr** (adding the entry card
      in `Explore` and fetching fresh batches of rounds continuously).
    - Interactive MapLibre guessing map: inspect/zoom photo, place guess pin, submit guess, reveal actual location +
      great-circle distance line & round score, and view final multi-round summary (for daily cards) or running
      score/streak (for endless mode).