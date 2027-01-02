use crate::api::album::service::{
    get_representative_thumbnail, get_representative_thumbnail_with_centroid,
};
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
struct LocationMediaMapping {
    location_id: i32,
    media_id: String,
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
    location_name: String,
    admin1: String,
    admin2: String,
    country_code: String,
    country_name: String,
    sort_timestamp: i64,
    timezone_offset_minutes: i32,
}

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
    // the loop below never triggers a separate full-table random sort per location.
    let cached_global_centroid =
        match KeyVectorStore::get_vector(&mut **tx, "global_centroid").await? {
            Some(vec) => Some(vec),
            None => sqlx::query_scalar::<_, Option<Vector>>(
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
            .map(|v| v.to_vec()),
        };

    // Fetch at most MAX_THUMBNAIL_CANDIDATES recent items per location via LATERAL LIMIT so
    // large home cities do not rank entire partitions before truncating.
    let mappings = sqlx::query_as::<_, LocationMediaMapping>(
        "SELECT loc.location_id, top.media_id \
         FROM unnest($2::int[]) AS loc(location_id) \
         CROSS JOIN LATERAL ( \
             SELECT m.id AS media_id \
             FROM media_item m \
             JOIN gps g ON m.id = g.media_item_id \
             WHERE m.user_id = $1 AND g.location_id = loc.location_id AND m.deleted = false \
             ORDER BY m.sort_timestamp DESC, m.id DESC \
             LIMIT $3 \
         ) AS top",
    )
    .bind(user_id)
    .bind(&loc_ids)
    .bind(MAX_THUMBNAIL_CANDIDATES)
    .fetch_all(&mut **tx)
    .await?;

    let mut loc_to_media: HashMap<i32, Vec<String>> = HashMap::new();
    for row in mappings {
        loc_to_media
            .entry(row.location_id)
            .or_default()
            .push(row.media_id);
    }

    let mut resolved = Vec::with_capacity(raw_locs.len());
    for loc in raw_locs {
        let media_item_ids = loc_to_media.remove(&loc.id).unwrap_or_default();
        let thumbnail_id = get_representative_thumbnail_with_centroid(
            tx,
            &media_item_ids,
            cached_global_centroid.as_deref(),
        )
        .await?;

        resolved.push(VisitedLocation {
            id: format!("place:{}", loc.id),
            name: loc.name,
            admin1: Some(loc.admin1),
            admin2: Some(loc.admin2),
            country_code: loc.country_code,
            country_name: loc.country_name,
            photo_count: loc.photo_count,
            thumbnail_id,
        });
    }
    Ok(resolved)
}

#[allow(clippy::too_many_lines)]
pub async fn get_visited_places(
    pool: &PgPool,
    user_id: i32,
) -> Result<Vec<VisitedLocation>, AppError> {
    let mut tx = pool.begin().await?;

    let rows = sqlx::query!(
        r#"
        WITH loc_stats AS (
            SELECT
                l.id,
                l.name,
                l.admin1,
                l.admin2,
                l.country_code,
                l.country_name,
                COUNT(*)::bigint AS photo_count,
                -- Intentionally MIN (not MAX): Explore is for discoverability, so the
                -- recent bucket surfaces newly visited first-time destinations instead
                -- of repeating everyday/home locations already covered by `common`.
                MIN(m.sort_timestamp) AS first_sort_timestamp
            FROM media_item m
            JOIN gps g ON m.id = g.media_item_id
            JOIN location l ON g.location_id = l.id
            WHERE m.user_id = $1 AND m.deleted = false
            GROUP BY l.id, l.name, l.admin1, l.admin2, l.country_code, l.country_name
        ),
        top_locs AS (
            SELECT
                id,
                name,
                admin1,
                admin2,
                country_code,
                country_name,
                photo_count,
                ROW_NUMBER() OVER (ORDER BY photo_count DESC, id DESC) AS rn
            FROM loc_stats
            ORDER BY photo_count DESC, id DESC
            LIMIT 30
        ),
        legendary_locs AS (
            SELECT id, name, admin1, admin2, country_code, country_name, photo_count
            FROM loc_stats
            WHERE photo_count >= 5 AND photo_count <= 20
            ORDER BY photo_count DESC, id DESC
            LIMIT 50
        ),
        recent_locs AS (
            SELECT id, name, admin1, admin2, country_code, country_name, photo_count
            FROM loc_stats
            WHERE photo_count >= 3
            ORDER BY first_sort_timestamp DESC, id DESC
            LIMIT 3
        )
        SELECT
            'common'::text AS "bucket!",
            id AS "id!",
            name AS "name!",
            admin1 AS "admin1!",
            admin2 AS "admin2!",
            country_code AS "country_code!",
            country_name AS "country_name!",
            photo_count AS "photo_count!"
        FROM top_locs
        WHERE rn <= 10
        UNION ALL
        SELECT 'rare'::text, id, name, admin1, admin2, country_code, country_name, photo_count
        FROM top_locs
        WHERE rn > 10
        UNION ALL
        SELECT 'legendary'::text, id, name, admin1, admin2, country_code, country_name, photo_count
        FROM legendary_locs
        UNION ALL
        SELECT 'recent'::text, id, name, admin1, admin2, country_code, country_name, photo_count
        FROM recent_locs
        "#,
        user_id
    )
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

    // Build an explicit predicate per scope so Postgres picks the right index instead of
    // planning around optional `($n IS NULL OR ...)` filters.
    let mut builder = QueryBuilder::<Postgres>::new(
        "SELECT \
            l.id AS location_id, \
            m.id AS media_item_id, \
            m.is_video, \
            m.has_thumbnails, \
            m.duration_ms::INT AS duration_ms, \
            (m.width::real / m.height::real) AS ratio, \
            g.latitude, \
            g.longitude, \
            l.name AS location_name, \
            l.admin1, \
            l.admin2, \
            l.country_code, \
            l.country_name, \
            (EXTRACT(EPOCH FROM m.sort_timestamp) * 1000)::BIGINT AS sort_timestamp, \
            ROUND(\
                EXTRACT(EPOCH FROM (m.taken_at_local - (m.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0\
            )::INT AS timezone_offset_minutes \
         FROM media_item m \
         JOIN gps g ON m.id = g.media_item_id \
         JOIN location l ON g.location_id = l.id \
         WHERE m.user_id = ",
    );
    builder.push_bind(user_id);
    builder.push(" AND m.deleted = false");
    match &scope {
        LocationScope::Place(id) => {
            builder.push(" AND l.id = ");
            builder.push_bind(*id);
        }
        LocationScope::Country(code) => {
            builder.push(" AND l.country_code = ");
            builder.push_bind(code.as_str());
        }
        LocationScope::Admin1 {
            country_code,
            admin1,
        } => {
            builder.push(" AND l.country_code = ");
            builder.push_bind(country_code.as_str());
            builder.push(" AND l.admin1 = ");
            builder.push_bind(admin1.as_str());
        }
    }
    builder.push(" ORDER BY m.sort_timestamp DESC, m.id DESC");

    let rows = builder
        .build_query_as::<LocationMediaRow>()
        .fetch_all(&mut *tx)
        .await?;

    if rows.is_empty() {
        let err_msg = match &scope {
            LocationScope::Place(id) => format!("Location {id} not found"),
            LocationScope::Country(code) => format!("Country {code} not found"),
            LocationScope::Admin1 {
                admin1,
                country_code,
            } => {
                format!("Region {admin1} in {country_code} not found")
            }
        };
        return Err(AppError::NotFound(err_msg));
    }

    let first = &rows[0];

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
        rows.iter().map(|r| r.media_item_id.clone()).collect()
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
        LocationScope::Place(_) => (
            first.location_name.clone(),
            Some(first.admin1.clone()),
            Some(first.admin2.clone()),
        ),
        LocationScope::Country(_) => (first.country_name.clone(), None, None),
        LocationScope::Admin1 { admin1, .. } => (admin1.clone(), Some(admin1.clone()), None),
    };

    Ok(LocationDetailsResponse {
        location: Some(VisitedLocation {
            id: location_key.to_string(),
            name,
            admin1: final_admin1,
            admin2: final_admin2,
            country_code: first.country_code.clone(),
            country_name: first.country_name.clone(),
            photo_count: items.len() as i64,
            thumbnail_id,
        }),
        items,
    })
}
