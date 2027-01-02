-- Partial index for Explore table default sort (taken_at_local DESC, id DESC)
CREATE INDEX idx_media_item_explore_date
    ON media_item (user_id, taken_at_local DESC, id DESC)
    WHERE deleted = false;
