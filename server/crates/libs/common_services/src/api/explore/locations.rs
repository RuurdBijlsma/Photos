use crate::api::album::service::get_representative_thumbnail;
use crate::api::app_error::AppError;
use crate::database::key_vector_store::KeyVectorStore;
use common_types::pb::api::{LocationDetailsResponse, LocationMediaItem, VisitedLocation};
use pgvector::Vector;
use sqlx::{PgPool, Postgres, QueryBuilder};
use std::collections::{HashMap, HashSet};

const MAX_THUMBNAIL_CANDIDATES: i64 = 300;
const MAX_THUMBNAIL_CANDIDATES_USIZE: usize = 300;

pub enum LocationScope {
    Place(i32),
    Country(String),
    Admin1 {
        country_code: String,
        admin1: String,
    },
}

impl LocationScope {
    pub fn parse(key: &str) -> Result<Self, AppError> {
        if let Some(rest) = key.strip_prefix("place:") {
            let id = rest
                .parse::<i32>()
                .map_err(|_| AppError::BadRequest("Invalid place ID format".to_owned()))?;
            Ok(Self::Place(id))
        } else if let Some(rest) = key.strip_prefix("country:") {
            if rest.is_empty() {
                return Err(AppError::BadRequest(
                    "Invalid country key. Expected country:code".to_owned(),
                ));
            }
            Ok(Self::Country(rest.to_string()))
        } else if let Some(rest) = key.strip_prefix("admin1:") {
            let Some((country_code, admin1)) = rest.split_once(':') else {
                return Err(AppError::BadRequest(
                    "Invalid admin1 key. Expected admin1:country_code:name".to_owned(),
                ));
            };
            if country_code.is_empty() || admin1.is_empty() {
                return Err(AppError::BadRequest(
                    "Invalid admin1 key. Expected admin1:country_code:name".to_owned(),
                ));
            }
            Ok(Self::Admin1 {
                country_code: country_code.to_string(),
                admin1: admin1.to_string(),
            })
        } else {
            // Backward-compatible fallback for plain numerical IDs
            let id = key
                .parse::<i32>()
                .map_err(|_| AppError::BadRequest("Invalid numeric location ID".to_owned()))?;
            Ok(Self::Place(id))
        }
    }
}

#[derive(Clone)]
struct RawLocation {
    id: i32,
    name: String,
    admin1: String,
    admin2: String,
    country_code: String,
    country_name: String,
    photo_count: i64,
}

#[derive(sqlx::FromRow)]
struct LocationThumbnailRow {
    location_id: i32,
    thumbnail_id: Option<String>,
}

#[derive(sqlx::FromRow)]
struct VisitedPlaceRow {
    bucket: String,
    id: i32,
    name: String,
    admin1: String,
    admin2: String,
    country_code: String,
    country_name: String,
    photo_count: i64,
}

#[derive(sqlx::FromRow)]
struct LocationMetadataRow {
    name: String,
    admin1: String,
    admin2: String,
    country_code: String,
    country_name: String,
}

#[derive(sqlx::FromRow)]
struct LocationMediaRow {
    location_id: i32,
    media_item_id: String,
    is_video: bool,
    has_thumbnails: bool,
    duration_ms: Option<i32>,
    ratio: f32,
    latitude: Option<f64>,
    longitude: Option<f64>,
    sort_timestamp: i64,
    timezone_offset_minutes: i32,
}

fn location_not_found_error(scope: &LocationScope) -> AppError {
    let err_msg = match scope {
        LocationScope::Place(id) => format!("Location {id} not found"),
        LocationScope::Country(code) => format!("Country {code} not found"),
        LocationScope::Admin1 {
            admin1,
            country_code,
        } => format!("Region {admin1} in {country_code} not found"),
    };
    AppError::NotFound(err_msg)
}

#[allow(clippy::too_many_lines)]
async fn resolve_locations(
    tx: &mut sqlx::Transaction<'_, Postgres>,
    user_id: i32,
    raw_locs: Vec<RawLocation>,
) -> Result<Vec<VisitedLocation>, AppError> {
    if raw_locs.is_empty() {
        return Ok(Vec::new());
    }

    let loc_ids: Vec<i32> = raw_locs.iter().map(|l| l.id).collect();
    // Compute the random sample fallback once when no cached global centroid exists so
    // scoring never triggers a separate full-table random sort per location.
    let cached_global_centroid: Option<Vector> =
        match KeyVectorStore::get_vector(&mut **tx, "global_centroid").await? {
            Some(vec) => Some(Vector::from(vec)),
            None => {
                sqlx::query_scalar::<_, Option<Vector>>(
                    "SELECT avg(embedding)::vector FROM ( \
                        SELECT embedding \
                        FROM visual_analysis \
                        WHERE deleted = false \
                        ORDER BY random() \
                        LIMIT 1000 \
                    ) AS sample",
                )
                .fetch_one(&mut **tx)
                .await?
            }
        };

    // Sample up to MAX_THUMBNAIL_CANDIDATES recent items per location and run contrastive
    // scoring + chronological middle-item fallback across all locations in a single query.
    let thumbnail_rows = sqlx::query_as::<_, LocationThumbnailRow>(
        "WITH candidates AS ( \
            SELECT loc.location_id, top.media_id, top.sort_timestamp \
            FROM unnest($2::int[]) AS loc(location_id) \
            CROSS JOIN LATERAL ( \
                SELECT m.id AS media_id, m.sort_timestamp \
                FROM media_item m \
                JOIN gps g ON m.id = g.media_item_id \
                WHERE m.user_id = $1 AND g.location_id = loc.location_id AND m.deleted = false \
                ORDER BY m.sort_timestamp DESC \
                LIMIT $3 \
            ) AS top \
        ), \
        candidate_counts AS ( \
            SELECT location_id, COUNT(*) AS total_count \
            FROM candidates \
            GROUP BY location_id \
        ), \
        target_embeddings AS ( \
            SELECT c.location_id, c.media_id, va.embedding \
            FROM candidates c \
            JOIN visual_analysis va \
              ON va.media_item_id = c.media_id AND va.deleted = false \
        ), \
        emb_stats AS ( \
            SELECT location_id, COUNT(*) AS emb_count, avg(embedding)::vector AS center \
            FROM target_embeddings \
            GROUP BY location_id \
        ), \
        global_centroid_val AS ( \
            SELECT $4::vector AS center \
        ), \
        scored AS ( \
            SELECT \
                t.location_id, \
                t.media_id, \
                ROW_NUMBER() OVER ( \
                    PARTITION BY t.location_id \
                    ORDER BY (t.embedding <=> gc.center) - (t.embedding <=> es.center) DESC \
                ) AS rn \
            FROM target_embeddings t \
            JOIN emb_stats es ON es.location_id = t.location_id \
            JOIN candidate_counts cc ON cc.location_id = t.location_id \
            CROSS JOIN global_centroid_val gc \
            WHERE gc.center IS NOT NULL \
              AND es.emb_count > (cc.total_count / 2) \
        ), \
        best_scored AS ( \
            SELECT location_id, media_id \
            FROM scored \
            WHERE rn = 1 \
        ), \
        ordered_fallback AS ( \
            SELECT \
                location_id, \
                media_id, \
                ROW_NUMBER() OVER (PARTITION BY location_id ORDER BY sort_timestamp) AS rn, \
                COUNT(*) OVER (PARTITION BY location_id) AS cnt \
            FROM candidates \
        ), \
        middle_fallback AS ( \
            SELECT location_id, media_id \
            FROM ordered_fallback \
            WHERE rn = (cnt / 2) + 1 \
        ) \
        SELECT \
            loc.location_id, \
            COALESCE(bs.media_id, mf.media_id) AS thumbnail_id \
        FROM unnest($2::int[]) AS loc(location_id) \
        LEFT JOIN best_scored bs ON bs.location_id = loc.location_id \
        LEFT JOIN middle_fallback mf ON mf.location_id = loc.location_id",
    )
    .bind(user_id)
    .bind(&loc_ids)
    .bind(MAX_THUMBNAIL_CANDIDATES)
    .bind(cached_global_centroid)
    .fetch_all(&mut **tx)
    .await?;

    let mut thumbnails: HashMap<i32, Option<String>> = thumbnail_rows
        .into_iter()
        .map(|row| (row.location_id, row.thumbnail_id))
        .collect();

    let resolved = raw_locs
        .into_iter()
        .map(|loc| {
            let thumbnail_id = thumbnails.remove(&loc.id).flatten();
            VisitedLocation {
                id: format!("place:{}", loc.id),
                name: loc.name,
                admin1: Some(loc.admin1),
                admin2: Some(loc.admin2),
                country_code: loc.country_code,
                country_name: loc.country_name,
                photo_count: loc.photo_count,
                thumbnail_id,
            }
        })
        .collect();
    Ok(resolved)
}

#[allow(clippy::too_many_lines)]
pub async fn get_visited_places(
    pool: &PgPool,
    user_id: i32,
) -> Result<Vec<VisitedLocation>, AppError> {
    let mut tx = pool.begin().await?;

    // Aggregate by g.location_id alone and join `location` only after UNION ALL so Postgres
    // does not hash and carry 5 text columns across every geotagged photo.
    let rows = sqlx::query_as::<_, VisitedPlaceRow>(
        "WITH loc_stats AS ( \
            SELECT \
                g.location_id AS id, \
                COUNT(*)::bigint AS photo_count, \
                MIN(m.sort_timestamp) AS first_sort_timestamp \
            FROM media_item m \
            JOIN gps g ON m.id = g.media_item_id \
            WHERE m.user_id = $1 AND m.deleted = false AND g.location_id IS NOT NULL \
            GROUP BY g.location_id \
        ), \
        top_locs AS ( \
            SELECT \
                id, \
                photo_count, \
                ROW_NUMBER() OVER (ORDER BY photo_count DESC, id DESC) AS rn \
            FROM loc_stats \
            ORDER BY photo_count DESC, id DESC \
            LIMIT 30 \
        ), \
        legendary_locs AS ( \
            SELECT id, photo_count \
            FROM loc_stats \
            WHERE photo_count >= 5 AND photo_count <= 20 \
            ORDER BY photo_count DESC, id DESC \
            LIMIT 50 \
        ), \
        recent_locs AS ( \
            SELECT id, photo_count \
            FROM loc_stats \
            WHERE photo_count >= 3 \
            ORDER BY first_sort_timestamp DESC, id DESC \
            LIMIT 3 \
        ), \
        buckets AS ( \
            SELECT 'common'::text AS bucket, id, photo_count FROM top_locs WHERE rn <= 10 \
            UNION ALL \
            SELECT 'rare'::text, id, photo_count FROM top_locs WHERE rn > 10 \
            UNION ALL \
            SELECT 'legendary'::text, id, photo_count FROM legendary_locs \
            UNION ALL \
            SELECT 'recent'::text, id, photo_count FROM recent_locs \
        ) \
        SELECT \
            b.bucket, \
            l.id, \
            l.name, \
            l.admin1, \
            l.admin2, \
            l.country_code, \
            l.country_name, \
            b.photo_count \
        FROM buckets b \
        JOIN location l ON l.id = b.id",
    )
    .bind(user_id)
    .fetch_all(&mut *tx)
    .await?;

    let mut common_all = Vec::new();
    let mut rare_all = Vec::new();
    let mut legendary_all = Vec::new();
    let mut recent_raw = Vec::new();

    for row in rows {
        let loc = RawLocation {
            id: row.id,
            name: row.name,
            admin1: row.admin1,
            admin2: row.admin2,
            country_code: row.country_code,
            country_name: row.country_name,
            photo_count: row.photo_count,
        };
        match row.bucket.as_str() {
            "common" => common_all.push(loc),
            "rare" => rare_all.push(loc),
            "legendary" => legendary_all.push(loc),
            "recent" => recent_raw.push(loc),
            _ => {}
        }
    }

    fastrand::shuffle(&mut common_all);
    fastrand::shuffle(&mut rare_all);
    fastrand::shuffle(&mut legendary_all);

    // Deduplicate before resolving thumbnails so overlapping buckets are only scored once.
    let mut seen_ids = HashSet::new();
    let mut selected_raw = Vec::new();
    for loc in common_all
        .into_iter()
        .take(3)
        .chain(rare_all.into_iter().take(3))
        .chain(legendary_all.into_iter().take(3))
        .chain(recent_raw)
    {
        if seen_ids.insert(loc.id) {
            selected_raw.push(loc);
        }
    }

    let mut all_locations = resolve_locations(&mut tx, user_id, selected_raw).await?;
    tx.commit().await?;

    fastrand::shuffle(&mut all_locations);
    Ok(all_locations)
}

#[allow(clippy::too_many_lines)]
pub async fn get_location(
    pool: &PgPool,
    user_id: i32,
    location_key: &str,
) -> Result<LocationDetailsResponse, AppError> {
    let scope = LocationScope::parse(location_key)?;
    let mut tx = pool.begin().await?;

    // Fetch location metadata once instead of repeating 5 text columns on every media item row.
    let mut meta_builder = QueryBuilder::<Postgres>::new(
        "SELECT l.name, l.admin1, l.admin2, l.country_code, l.country_name ",
    );
    match &scope {
        LocationScope::Place(id) => {
            meta_builder.push("FROM location l WHERE l.id = ");
            meta_builder.push_bind(*id);
        }
        LocationScope::Country(code) => {
            meta_builder.push(
                "FROM media_item m \
                 JOIN gps g ON m.id = g.media_item_id \
                 JOIN location l ON g.location_id = l.id \
                 WHERE m.user_id = ",
            );
            meta_builder.push_bind(user_id);
            meta_builder.push(" AND m.deleted = false AND l.country_code = ");
            meta_builder.push_bind(code.as_str());
            meta_builder.push(" ORDER BY m.sort_timestamp DESC LIMIT 1");
        }
        LocationScope::Admin1 {
            country_code,
            admin1,
        } => {
            meta_builder.push(
                "FROM media_item m \
                 JOIN gps g ON m.id = g.media_item_id \
                 JOIN location l ON g.location_id = l.id \
                 WHERE m.user_id = ",
            );
            meta_builder.push_bind(user_id);
            meta_builder.push(" AND m.deleted = false AND l.country_code = ");
            meta_builder.push_bind(country_code.as_str());
            meta_builder.push(" AND l.admin1 = ");
            meta_builder.push_bind(admin1.as_str());
            meta_builder.push(" ORDER BY m.sort_timestamp DESC LIMIT 1");
        }
    }

    let Some(meta) = meta_builder
        .build_query_as::<LocationMetadataRow>()
        .fetch_optional(&mut *tx)
        .await?
    else {
        return Err(location_not_found_error(&scope));
    };

    // Build an explicit predicate per scope so Postgres picks the right index instead of
    // planning around optional `($n IS NULL OR ...)` filters.
    let mut builder = QueryBuilder::<Postgres>::new(
        "SELECT \
            g.location_id, \
            m.id AS media_item_id, \
            m.is_video, \
            m.has_thumbnails, \
            m.duration_ms::INT AS duration_ms, \
            (m.width::real / m.height::real) AS ratio, \
            g.latitude, \
            g.longitude, \
            (EXTRACT(EPOCH FROM m.sort_timestamp) * 1000)::BIGINT AS sort_timestamp, \
            ROUND(\
                EXTRACT(EPOCH FROM (m.taken_at_local - (m.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0\
            )::INT AS timezone_offset_minutes \
         FROM media_item m \
         JOIN gps g ON m.id = g.media_item_id",
    );
    match &scope {
        LocationScope::Place(id) => {
            builder.push(" WHERE m.user_id = ");
            builder.push_bind(user_id);
            builder.push(" AND m.deleted = false AND g.location_id = ");
            builder.push_bind(*id);
            builder.push(" ORDER BY m.sort_timestamp DESC, m.id DESC");
        }
        LocationScope::Country(code) => {
            builder.push(" JOIN location l ON g.location_id = l.id WHERE m.user_id = ");
            builder.push_bind(user_id);
            builder.push(" AND m.deleted = false AND l.country_code = ");
            builder.push_bind(code.as_str());
            // Keep idx_media_item_geo_lookup order (id is INCLUDE, not a key column).
            builder.push(" ORDER BY m.sort_timestamp DESC");
        }
        LocationScope::Admin1 {
            country_code,
            admin1,
        } => {
            builder.push(" JOIN location l ON g.location_id = l.id WHERE m.user_id = ");
            builder.push_bind(user_id);
            builder.push(" AND m.deleted = false AND l.country_code = ");
            builder.push_bind(country_code.as_str());
            builder.push(" AND l.admin1 = ");
            builder.push_bind(admin1.as_str());
            // Keep idx_media_item_geo_lookup order (id is INCLUDE, not a key column).
            builder.push(" ORDER BY m.sort_timestamp DESC");
        }
    }

    let rows = builder
        .build_query_as::<LocationMediaRow>()
        .fetch_all(&mut *tx)
        .await?;

    if rows.is_empty() {
        return Err(location_not_found_error(&scope));
    }

    let items: Vec<LocationMediaItem> = rows
        .iter()
        .map(|r| LocationMediaItem {
            id: r.media_item_id.clone(),
            location_id: r.location_id,
            is_video: r.is_video,
            has_thumbnails: r.has_thumbnails,
            duration_ms: r.duration_ms,
            ratio: r.ratio,
            latitude: r.latitude,
            longitude: r.longitude,
            sort_timestamp: Some(r.sort_timestamp),
            timezone_offset_minutes: Some(r.timezone_offset_minutes),
        })
        .collect();

    // Evenly sample up to MAX_THUMBNAIL_CANDIDATES_USIZE items across broad scopes so
    // representative thumbnail scoring stays bounded.
    let media_item_ids: Vec<String> = if rows.len() <= MAX_THUMBNAIL_CANDIDATES_USIZE {
        rows.into_iter().map(|r| r.media_item_id).collect()
    } else {
        (0..MAX_THUMBNAIL_CANDIDATES_USIZE)
            .map(|i| {
                let idx = (i * rows.len()) / MAX_THUMBNAIL_CANDIDATES_USIZE;
                rows[idx].media_item_id.clone()
            })
            .collect()
    };
    let thumbnail_id = get_representative_thumbnail(&mut tx, &media_item_ids).await?;

    tx.commit().await?;

    let (name, final_admin1, final_admin2) = match &scope {
        LocationScope::Place(_) => (meta.name, Some(meta.admin1), Some(meta.admin2)),
        LocationScope::Country(_) => (meta.country_name.clone(), None, None),
        LocationScope::Admin1 { admin1, .. } => (admin1.clone(), Some(admin1.clone()), None),
    };

    Ok(LocationDetailsResponse {
        location: Some(VisitedLocation {
            id: location_key.to_string(),
            name,
            admin1: final_admin1,
            admin2: final_admin2,
            country_code: meta.country_code,
            country_name: meta.country_name,
            photo_count: items.len() as i64,
            thumbnail_id,
        }),
        items,
    })
}
