-- Include taken_at_local in the covering index for /api/photos/geo so
-- timezone_offset_minutes can be computed without breaking the Index-Only Scan.
DROP INDEX IF EXISTS idx_media_item_geo_lookup;

CREATE INDEX idx_media_item_geo_lookup
    ON media_item (user_id, sort_timestamp DESC)
    INCLUDE (id, width, height, is_video, has_thumbnails, duration_ms, taken_at_local)
    WHERE deleted = false;
