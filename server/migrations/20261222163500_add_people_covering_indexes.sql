-- Covering indexes for PersonStore photo_counts aggregation so Postgres can use
-- index-only scans instead of fetching wide face (VECTOR(512)) and
-- visual_analysis (VECTOR(768) STORAGE MAIN) heap pages.
CREATE INDEX idx_face_cluster_va
    ON face (face_cluster_id) INCLUDE (visual_analysis_id);

DROP INDEX IF EXISTS idx_face_cluster_id;

CREATE INDEX idx_visual_analysis_id_live
    ON visual_analysis (id) INCLUDE (media_item_id, user_id)
    WHERE deleted = false;
