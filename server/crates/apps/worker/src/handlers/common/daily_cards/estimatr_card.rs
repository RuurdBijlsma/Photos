use crate::handlers::common::daily_cards::DailyCardGenerator;
use app_state::AppSettings;
use async_trait::async_trait;
use common_services::api::album::service::get_representative_thumbnail;
use common_services::database::key_json_store::KeyJsonStore;
use sqlx::PgTransaction;

pub struct LocationEstimatrCardGenerator;

#[async_trait]
#[allow(clippy::too_many_lines)]
impl DailyCardGenerator for LocationEstimatrCardGenerator {
    fn card_type(&self) -> &'static str {
        "estimatr"
    }

    async fn generate(
        &self,
        tx: &mut PgTransaction<'_>,
        user_id: i32,
        settings: &AppSettings,
    ) -> color_eyre::Result<()> {
        let count = sqlx::query_scalar!(
            "SELECT COUNT(*) FROM daily_card WHERE user_id = $1 AND card_type = 'estimatr' AND shown = false",
            user_id
        )
            .fetch_one(&mut **tx)
            .await?
            .unwrap_or(0);

        if count >= 7 {
            return Ok(());
        }

        let cards_to_generate = 7 - count;
        let limit = settings.daily_cards.estimatr.rounds_per_day;

        // Fetch user's frequent GPS locations (largest cluster first) and calculated total area
        let frequent_locations =
            KeyJsonStore::get_value(&mut **tx, "frequent_locations", Some(user_id)).await?;
        let total_area_sq_km =
            KeyJsonStore::get_value(&mut **tx, "total_area_sq_km", Some(user_id)).await?;

        // Exclude the N most frequent locations so home photos don't make the game trivial
        let excluded_top_clusters = settings.daily_cards.estimatr.excluded_top_clusters;
        let mut exclusion_zones: Vec<(f64, f64)> = frequent_locations
            .as_ref()
            .and_then(serde_json::Value::as_array)
            .map_or_else(Vec::new, |entries| {
                entries
                    .iter()
                    .filter_map(|entry| {
                        let lat = entry.get("latitude").and_then(serde_json::Value::as_f64)?;
                        let lon = entry.get("longitude").and_then(serde_json::Value::as_f64)?;
                        Some((lat, lon))
                    })
                    .collect()
            });
        exclusion_zones.truncate(excluded_top_clusters);
        let exclusion_radius = if exclusion_zones.is_empty() {
            0.0
        } else {
            10.0 // 10 km exclusion zone per location
        };
        let zones_json = serde_json::Value::Array(
            exclusion_zones
                .iter()
                .map(|(lat, lon)| serde_json::json!({ "latitude": lat, "longitude": lon }))
                .collect(),
        );

        let area_km2 = total_area_sq_km
            .and_then(|v| v.as_f64())
            .filter(|&v| v > 0.0)
            .unwrap_or(10_530_000.0); // Fallback to a default size if not calculated

        for _ in 0..cards_to_generate {
            // Select random media items with valid GPS, prioritizing those outside all
            // exclusion zones (the N most frequent locations).
            let mut items = sqlx::query!(
                r#"
                SELECT m.id, m.width, m.height, m.is_video, m.use_panorama_viewer,
                       g.latitude, g.longitude, m.duration_ms, m.taken_at_local, m.has_thumbnails
                FROM media_item m
                JOIN gps g ON m.id = g.media_item_id
                WHERE m.user_id = $1 AND m.deleted = false
                  AND g.latitude != 0.0 AND g.longitude != 0.0
                ORDER BY
                  (CASE
                    WHEN $2::double precision = 0.0 THEN 1
                    WHEN NOT EXISTS (
                      SELECT 1
                      FROM jsonb_array_elements($4::jsonb) AS zones(value)
                      WHERE sqrt(power((g.longitude - (zones.value->>'longitude')::double precision) * cos(radians((zones.value->>'latitude')::double precision)), 2) + power(g.latitude - (zones.value->>'latitude')::double precision, 2)) * 111.32 <= $2::double precision
                    ) THEN 1
                    ELSE 0
                  END) DESC,
                  random()
                LIMIT $3
                "#,
                user_id,
                exclusion_radius,
                limit,
                zones_json,
            )
                .fetch_all(&mut **tx)
                .await?;

            if items.is_empty() {
                break;
            }

            let item_ids: Vec<String> = items.iter().map(|i| i.id.clone()).collect();
            let thumbnail_id = get_representative_thumbnail(tx, &item_ids)
                .await
                .map_err(|e| {
                    color_eyre::eyre::eyre!("Failed to get representative thumbnail: {:?}", e)
                })?;

            // Rearrange `items` so the thumbnail item is at index 0
            if let Some(ref thumb_id) = thumbnail_id
                && let Some(pos) = items.iter().position(|i| &i.id == thumb_id)
            {
                let item = items.remove(pos);
                items.insert(0, item);
            }

            let rounds: Vec<serde_json::Value> = items
                .iter()
                .map(|i| {
                    serde_json::json!({
                        "mediaItem": {
                            "id": i.id,
                            "ratio": f64::from(i.width) / f64::from(i.height),
                            "durationMs": i.duration_ms,
                            "hasThumbnails": i.has_thumbnails,
                            "isVideo": i.is_video,
                            "width": i.width,
                            "height": i.height,
                            "usePanoramaViewer": i.use_panorama_viewer,
                            "takenAtLocal": i.taken_at_local,
                        },
                        "latitude": i.latitude,
                        "longitude": i.longitude,
                    })
                })
                .collect();

            let payload = serde_json::json!({
                "rounds": rounds,
                "areaKm2": area_km2,
            });

            sqlx::query!(
                r#"
                INSERT INTO daily_card (user_id, card_type, title, subtitle, thumbnail_media_item_id, payload)
                VALUES ($1, 'estimatr', 'Location Estimatr', 'Where was this taken?', $2, $3)
                "#,
                user_id,
                thumbnail_id,
                payload
            )
                .execute(&mut **tx)
                .await?;
        }

        Ok(())
    }
}
