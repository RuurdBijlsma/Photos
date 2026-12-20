use crate::context::WorkerContext;
use crate::handlers::JobResult;
use color_eyre::Result;
use common_services::database::jobs::Job;
use common_services::database::key_json_store::KeyJsonStore;
use common_services::database::user_store::UserStore;
use sqlx::PgPool;
use std::collections::HashMap;
use tracing::{info, warn};

#[derive(Debug, Clone, serde::Deserialize, serde::Serialize)]
struct ItemCoord {
    latitude: f64,
    longitude: f64,
}

async fn store_empty_vars(pool: &PgPool, user_id: i32) -> Result<()> {
    KeyJsonStore::set_value(
        pool,
        "total_area_sq_km",
        &serde_json::json!(0.0),
        Some(user_id),
    )
    .await?;
    KeyJsonStore::set_value(
        pool,
        "frequent_locations",
        &serde_json::Value::Null,
        Some(user_id),
    )
    .await?;

    Ok(())
}

/// Fragments within this radius (km) of each other count as the same place.
const MERGE_RADIUS_KM: f64 = 10.0;

/// Equirectangular approximation of the distance in km, fine at city scale.
fn distance_km(a: &ItemCoord, b: &ItemCoord) -> f64 {
    let dx = (a.longitude - b.longitude) * b.latitude.to_radians().cos();
    let dy = a.latitude - b.latitude;
    dx.hypot(dy) * 111.32
}

/// Merges clusters whose centroids are within `MERGE_RADIUS_KM` of each other,
/// weighting the merged centroid by photo count. Largest group first.
// Photo counts are far below 2^53, so the f64 casts lose no precision
#[allow(clippy::cast_precision_loss)]
fn merge_nearby_clusters(fragments: &[(ItemCoord, usize)]) -> Vec<(ItemCoord, usize)> {
    let mut sorted: Vec<(ItemCoord, usize)> = fragments.to_vec();
    sorted.sort_by_key(|a| std::cmp::Reverse(a.1));

    let mut groups: Vec<(ItemCoord, usize)> = Vec::new();
    for (coord, count) in &sorted {
        // Join the closest group within the merge radius, else start a new group
        let mut best: Option<(usize, f64)> = None;
        for (i, (group, _)) in groups.iter().enumerate() {
            let d = distance_km(coord, group);
            if d <= MERGE_RADIUS_KM && best.is_none_or(|(_, best_d)| d < best_d) {
                best = Some((i, d));
            }
        }

        match best {
            Some((i, _)) => {
                let (group_lat, group_lon, group_count) = {
                    let (g, c) = &groups[i];
                    (g.latitude, g.longitude, *c)
                };
                let total = group_count + *count;
                let w = group_count as f64 / total as f64;
                groups[i] = (
                    ItemCoord {
                        latitude: f64::mul_add(coord.latitude, 1.0 - w, group_lat * w),
                        longitude: f64::mul_add(coord.longitude, 1.0 - w, group_lon * w),
                    },
                    total,
                );
            }
            None => groups.push((coord.clone(), *count)),
        }
    }

    groups.sort_by_key(|a| std::cmp::Reverse(a.1));
    groups
}

/// Clusters GPS coordinates with HDBSCAN and returns one entry per frequent
/// "place" as (centroid, photo count), largest first. HDBSCAN with these small
/// parameters shatters a home area into many tiny fragments, so fragments within
/// `MERGE_RADIUS_KM` of each other are merged into a single place. Falls back to
/// the most recurring exact coordinate when HDBSCAN finds no clusters.
async fn find_frequent_locations(coordinates: &[ItemCoord]) -> Vec<(ItemCoord, usize)> {
    // Cluster by lat/lon coordinates with HDBSCAN
    let min_cluster_size = 2;
    let min_samples = 2;

    let embeddings: Vec<Vec<f32>> = coordinates
        .iter()
        .map(|c| vec![c.latitude as f32, c.longitude as f32])
        .collect();

    if embeddings.len() > min_samples {
        // Raw lat/lon centroids: never normalize, that would destroy the coordinates
        match crate::handlers::common::clustering::run_hdbscan(
            embeddings,
            min_cluster_size,
            min_samples,
            false,
        )
        .await
        {
            Ok((labels, centroids)) => {
                let mut cluster_counts: HashMap<usize, usize> = HashMap::new();
                for &label in &labels {
                    if label >= 0 {
                        *cluster_counts.entry(label as usize).or_insert(0) += 1;
                    }
                }

                let locations: Vec<(ItemCoord, usize)> = cluster_counts
                    .into_iter()
                    .filter_map(|(label, count)| {
                        let centroid = centroids.get(label)?;
                        if centroid.len() < 2 {
                            return None;
                        }
                        Some((
                            ItemCoord {
                                latitude: f64::from(centroid[0]),
                                longitude: f64::from(centroid[1]),
                            },
                            count,
                        ))
                    })
                    .collect();

                if !locations.is_empty() {
                    return merge_nearby_clusters(&locations);
                }
            }
            Err(e) => {
                warn!(
                    "HDBSCAN clustering failed during system stats calculation: {:?}",
                    e
                );
            }
        }
    }

    // Fallback: If HDBSCAN didn't return any cluster but data exists,
    // find the most recurring coordinate based on high resolution rounding.
    let mut coord_counts: HashMap<(i32, i32), usize> = HashMap::new();
    for coord in coordinates {
        let lat_key = (coord.latitude * 10000.0).round() as i32;
        let lon_key = (coord.longitude * 10000.0).round() as i32;
        *coord_counts.entry((lat_key, lon_key)).or_insert(0) += 1;
    }

    // coordinates is never empty here, so there is always at least one entry
    let ((lat_key, lon_key), count) = coord_counts
        .into_iter()
        .max_by_key(|&(_, count)| count)
        .expect("coord_counts is not empty");

    vec![(
        ItemCoord {
            latitude: f64::from(lat_key) / 10000.0,
            longitude: f64::from(lon_key) / 10000.0,
        },
        count,
    )]
}

#[allow(clippy::suspicious_operation_groupings)]
fn calculate_coordinates_area(coordinates: &Vec<ItemCoord>) -> f64 {
    let mut min_lat = f64::MAX;
    let mut max_lat = f64::MIN;
    let mut min_lon = f64::MAX;
    let mut max_lon = f64::MIN;

    for coord in coordinates {
        if coord.latitude < min_lat {
            min_lat = coord.latitude;
        }
        if coord.latitude > max_lat {
            max_lat = coord.latitude;
        }
        if coord.longitude < min_lon {
            min_lon = coord.longitude;
        }
        if coord.longitude > max_lon {
            max_lon = coord.longitude;
        }
    }

    // Earth's mean radius in kilometers (WGS-84)
    let r = 6371.0088_f64;
    let lat1_rad = min_lat.to_radians();
    let lat2_rad = max_lat.to_radians();
    let lon1_rad = min_lon.to_radians();
    let lon2_rad = max_lon.to_radians();

    // Span in longitude (adjust for potential antimeridian crossing bounds)
    let delta_lon = if lon2_rad >= lon1_rad {
        lon2_rad - lon1_rad
    } else {
        2.0f64.mul_add(std::f64::consts::PI, lon2_rad - lon1_rad)
    };

    // Calculate spherical area of the bounding box sector: R^2 * (sin(lat2) - sin(lat1)) * delta_lon
    r * r * (lat2_rad.sin() - lat1_rad.sin()) * delta_lon
}

pub async fn handle(context: &WorkerContext, _job: &Job) -> Result<JobResult> {
    info!("📊 calc system stats...");

    let users = UserStore::list_user_ids(&context.pool).await?;
    for user_id in users {
        // Query all latitudes and longitudes from non-deleted media items
        let coordinates = sqlx::query_as!(
            ItemCoord,
            r#"
                SELECT gps.latitude, gps.longitude
                FROM gps
                JOIN media_item ON media_item.id = gps.media_item_id
                WHERE media_item.deleted = false AND user_id = $1
            "#,
            user_id
        )
        .fetch_all(&context.pool)
        .await?;

        if coordinates.is_empty() {
            info!("No geotagged media items found for user {user_id}, storing empty stats.");
            store_empty_vars(&context.pool, user_id).await?;
            continue;
        }

        // Calc & store area
        let total_area_val = serde_json::json!(calculate_coordinates_area(&coordinates));
        KeyJsonStore::set_value(
            &context.pool,
            "total_area_sq_km",
            &total_area_val,
            Some(user_id),
        )
        .await?;

        // Calc and store frequent locations, largest cluster first
        let locations = find_frequent_locations(&coordinates).await;
        let locations_val = serde_json::Value::Array(
            locations
                .into_iter()
                .map(|(coord, count)| {
                    serde_json::json!({
                        "latitude": coord.latitude,
                        "longitude": coord.longitude,
                        "count": count,
                    })
                })
                .collect(),
        );
        KeyJsonStore::set_value(
            &context.pool,
            "frequent_locations",
            &locations_val,
            Some(user_id),
        )
        .await?;

        info!(
            "Saved system stats separately - total_area_sq_km: {}, frequent_locations: {}",
            total_area_val, locations_val
        );
    }

    Ok(JobResult::Done)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cluster(center_lat: f64, center_lon: f64, count: usize) -> Vec<ItemCoord> {
        (0..count)
            .map(|i| {
                let t = f64::from(u32::try_from(i).expect("test index fits in u32")) * 0.618_034;
                ItemCoord {
                    latitude: f64::mul_add((t * 13.0).sin(), 0.01, center_lat),
                    longitude: f64::mul_add((t * 7.0).cos(), 0.01, center_lon),
                }
            })
            .collect()
    }

    /// Regression test: frequent locations must be real coordinates near the GPS
    /// clusters (here: Sneek, a second place, and a trip spot), largest first,
    /// not normalized unit vectors. HDBSCAN fragments each blob, but fragments
    /// within `MERGE_RADIUS_KM` must merge back into one place per blob.
    #[tokio::test]
    async fn frequent_locations_are_real_coordinates_largest_first() {
        let mut coordinates = cluster(53.042, 5.663, 500); // home (Sneek)
        coordinates.extend(cluster(51.892, 5.082, 300)); // second most visited place
        coordinates.extend(cluster(52.370, 4.895, 40)); // occasional trip

        let locations = find_frequent_locations(&coordinates).await;
        let centers = [(53.042, 5.663), (51.892, 5.082), (52.370, 4.895)];

        assert_eq!(
            locations.len(),
            3,
            "expected one merged place per blob, got {locations:?}"
        );
        assert!(
            locations.windows(2).all(|w| w[0].1 >= w[1].1),
            "expected places sorted by count descending, got {locations:?}"
        );

        // Every centroid must be a real coordinate near one of the clusters,
        // never a normalized unit vector (the old bug stored ~0.99/0.11 for Sneek).
        for (coord, count) in &locations {
            let near = centers.iter().any(|(lat, lon)| {
                (coord.latitude - lat).abs() < 0.5 && (coord.longitude - lon).abs() < 0.5
            });
            assert!(
                near,
                "centroid lat={}, lon={} (count {}) is not near any cluster",
                coord.latitude, coord.longitude, count
            );
        }

        for (lat, lon) in centers {
            assert!(
                locations
                    .iter()
                    .any(|(c, _)| (c.latitude - lat).abs() < 0.5
                        && (c.longitude - lon).abs() < 0.5),
                "no place near lat={lat}, lon={lon}, got {locations:?}"
            );
        }
    }
}
