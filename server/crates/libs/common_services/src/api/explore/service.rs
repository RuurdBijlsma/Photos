use crate::api::app_error::AppError;
use crate::api::explore::interfaces::{
    DayOfWeekBucket, ExploreMediaItem, ExploreTableQuery, HistogramResponse, HourOfDayBucket,
    PaginatedExploreTableResponse, WeekOfYearBucket,
};
use sqlx::{PgPool, Postgres, QueryBuilder};

pub struct ExploreSort {
    pub column: &'static str,
    pub direction: &'static str,
}

/// Maps safe API fields to qualified database columns with table aliases.
/// Prevents SQL injection and avoids ambiguous column database errors on joins.
#[must_use]
pub fn map_explore_field_to_column(field: &str) -> Option<&'static str> {
    match field {
        "id" => Some("m.id"),
        "filename" => Some("m.filename"),
        "is_video" | "isVideo" => Some("m.is_video"),
        "taken_at_local" | "takenAtLocal" => Some("m.taken_at_local"),
        "duration_ms" | "durationMs" => Some("m.duration_ms"),
        "latitude" => Some("g.latitude"),
        "longitude" => Some("g.longitude"),
        "altitude" => Some("g.altitude"),
        "temp" | "temperature" => Some("w.temperature"),
        "wind_speed" | "windSpeed" => Some("w.wind_speed"),
        "iso" => Some("c.iso"),
        "exposure_time" | "exposureTime" | "shutter_speed" | "shutterSpeed" => {
            Some("c.exposure_time")
        }
        "aperture" => Some("c.aperture"),
        "focal_length" | "focalLength" => Some("c.focal_length"),
        "size_bytes" | "sizeBytes" => Some("f.size_bytes"),
        "relative_humidity" | "relativeHumidity" => Some("w.relative_humidity"),
        "precipitation" => Some("w.precipitation"),
        "snow" => Some("w.snow"),
        _ => None,
    }
}

pub fn parse_explore_sort(sort_str: &str) -> Result<ExploreSort, AppError> {
    let parts: Vec<&str> = sort_str.splitn(2, ':').collect();
    if parts.is_empty() {
        return Err(AppError::BadRequest(
            "Sort parameter cannot be empty".to_owned(),
        ));
    }

    let raw_field = parts[0];
    let column = map_explore_field_to_column(raw_field)
        .ok_or_else(|| AppError::BadRequest(format!("Invalid sort field: {raw_field}")))?;

    let direction = if parts.len() == 2 {
        let dir = parts[1].to_lowercase();
        if dir == "desc" || dir == "descending" {
            "DESC"
        } else if dir == "asc" || dir == "ascending" {
            "ASC"
        } else {
            return Err(AppError::BadRequest(format!(
                "Invalid sort direction '{dir}'. Must be 'asc' or 'desc'"
            )));
        }
    } else {
        "ASC"
    };

    Ok(ExploreSort { column, direction })
}

#[allow(clippy::too_many_lines)]
pub async fn get_explore_table(
    pool: &PgPool,
    user_id: i32,
    query: ExploreTableQuery,
) -> Result<PaginatedExploreTableResponse, AppError> {
    // 1. Parse and validate sorting parameters
    let mut sorts = Vec::new();
    for s_str in &query.sort {
        for part in s_str.split(',') {
            let part_trimmed = part.trim();
            if !part_trimmed.is_empty() {
                sorts.push(parse_explore_sort(part_trimmed)?);
            }
        }
    }

    // Default sorting order if none was provided
    if sorts.is_empty() {
        sorts.push(ExploreSort {
            column: "m.taken_at_local",
            direction: "DESC",
        });
    }
    if !sorts.iter().any(|s| s.column == "m.id") {
        sorts.push(ExploreSort {
            column: "m.id",
            direction: "DESC",
        });
    }

    // 2. Pagination limits
    let limit = query.limit.unwrap_or(50).clamp(1, 100);
    let offset = if let Some(off) = query.offset {
        off.max(0)
    } else if let Some(pg) = query.page {
        ((pg - 1).max(0)) * limit
    } else {
        0
    };

    // 3. Count matching active media items (skip when client already has total from page 0)
    let total = if query.include_total.unwrap_or(true) {
        let mut count_builder = QueryBuilder::<Postgres>::new("SELECT COUNT(*) FROM media_item m");
        count_builder.push(" WHERE m.user_id = ");
        count_builder.push_bind(user_id);
        count_builder.push(" AND m.deleted = false");

        let count_query = count_builder.build_query_scalar::<i64>();
        count_query.fetch_one(pool).await?
    } else {
        0
    };

    // 4. Paginate IDs first using only the satellite tables referenced by ORDER BY,
    // then join all satellite tables only for the winning page rows.
    let needs_gps = sorts.iter().any(|s| s.column.starts_with("g."));
    let needs_weather = sorts.iter().any(|s| s.column.starts_with("w."));
    let needs_camera = sorts.iter().any(|s| s.column.starts_with("c."));
    let needs_features = sorts.iter().any(|s| s.column.starts_with("f."));

    let push_order_by = |builder: &mut QueryBuilder<Postgres>| {
        builder.push(" ORDER BY ");
        for (i, sort) in sorts.iter().enumerate() {
            if i > 0 {
                builder.push(", ");
            }
            builder.push(sort.column);
            if matches!(sort.column, "m.taken_at_local" | "m.id") {
                builder.push(" ");
                builder.push(sort.direction);
            } else if sort.direction == "DESC" {
                builder.push(" DESC NULLS LAST");
            } else {
                builder.push(" ASC NULLS LAST");
            }
        }
    };

    let mut select_builder = QueryBuilder::<Postgres>::new(
        "WITH page_ids AS MATERIALIZED (SELECT m.id FROM media_item m",
    );
    if needs_gps {
        select_builder.push(" LEFT JOIN gps g ON m.id = g.media_item_id");
    }
    if needs_weather {
        select_builder.push(" LEFT JOIN weather w ON m.id = w.media_item_id");
    }
    if needs_camera {
        select_builder.push(" LEFT JOIN camera_settings c ON m.id = c.media_item_id");
    }
    if needs_features {
        select_builder.push(" LEFT JOIN media_features f ON m.id = f.media_item_id");
    }
    select_builder.push(" WHERE m.user_id = ");
    select_builder.push_bind(user_id);
    select_builder.push(" AND m.deleted = false");
    push_order_by(&mut select_builder);
    select_builder.push(" LIMIT ");
    select_builder.push_bind(limit);
    select_builder.push(" OFFSET ");
    select_builder.push_bind(offset);
    select_builder.push(
        ") SELECT \
            m.id, \
            m.filename, \
            m.is_video, \
            m.has_thumbnails, \
            m.duration_ms, \
            m.taken_at_local, \
            g.latitude, \
            g.longitude, \
            g.altitude, \
            w.temperature, \
            w.wind_speed, \
            w.relative_humidity, \
            w.precipitation, \
            w.snow, \
            c.iso, \
            c.exposure_time, \
            c.aperture, \
            c.focal_length, \
            f.size_bytes, \
            (m.width::REAL / m.height::REAL) AS ratio, \
            (EXTRACT(EPOCH FROM m.sort_timestamp) * 1000)::BIGINT AS sort_timestamp, \
            ROUND(EXTRACT(EPOCH FROM (m.taken_at_local - (m.sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT AS timezone_offset_minutes \
         FROM page_ids p \
         JOIN media_item m ON m.id = p.id \
         LEFT JOIN gps g ON m.id = g.media_item_id \
         LEFT JOIN weather w ON m.id = w.media_item_id \
         LEFT JOIN camera_settings c ON m.id = c.media_item_id \
         LEFT JOIN media_features f ON m.id = f.media_item_id",
    );
    push_order_by(&mut select_builder);

    let select_query = select_builder.build_query_as::<ExploreMediaItem>();
    let data = select_query.fetch_all(pool).await?;

    Ok(PaginatedExploreTableResponse {
        data,
        total,
        limit,
        offset,
    })
}

const PG_DAY_LABELS: [&str; 7] = [
    "Sunday",
    "Monday",
    "Tuesday",
    "Wednesday",
    "Thursday",
    "Friday",
    "Saturday",
];

pub async fn get_histograms(pool: &PgPool, user_id: i32) -> Result<HistogramResponse, AppError> {
    let rows = sqlx::query!(
        r#"
        SELECT
            EXTRACT(DOW FROM taken_at_local)::int AS "dow?",
            EXTRACT(WEEK FROM taken_at_local)::int AS "week?",
            EXTRACT(HOUR FROM taken_at_local)::int AS "hour?",
            COUNT(*)::bigint AS "count!"
        FROM media_item
        WHERE user_id = $1 AND deleted = false
        GROUP BY GROUPING SETS (
            (EXTRACT(DOW FROM taken_at_local)::int),
            (EXTRACT(WEEK FROM taken_at_local)::int),
            (EXTRACT(HOUR FROM taken_at_local)::int)
        )
        "#,
        user_id
    )
    .fetch_all(pool)
    .await?;

    let mut day_of_week = Vec::new();
    let mut week_of_year = Vec::new();
    let mut hour_of_day = Vec::new();

    for row in rows {
        if let Some(dow) = row.dow {
            day_of_week.push(DayOfWeekBucket {
                day: dow,
                label: PG_DAY_LABELS
                    .get(dow as usize)
                    .unwrap_or(&"Unknown")
                    .to_string(),
                count: row.count,
            });
        } else if let Some(week) = row.week {
            week_of_year.push(WeekOfYearBucket {
                week,
                count: row.count,
            });
        } else if let Some(hour) = row.hour {
            hour_of_day.push(HourOfDayBucket {
                hour,
                count: row.count,
            });
        }
    }

    // Since grouping sets do not guarantee output ordering across sets,
    // we perform a quick sort on each bucket category here in Rust.
    day_of_week.sort_by_key(|b| b.day);
    week_of_year.sort_by_key(|b| b.week);
    hour_of_day.sort_by_key(|b| b.hour);

    Ok(HistogramResponse {
        day_of_week,
        week_of_year,
        hour_of_day,
    })
}
