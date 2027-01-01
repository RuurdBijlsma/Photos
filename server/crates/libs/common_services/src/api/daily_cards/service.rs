use crate::api::app_error::AppError;
use crate::api::daily_cards::interfaces::DailyCardResponse;
use app_state::AppSettings;
use chrono::NaiveDate;
use rand::RngExt;
use sqlx::PgPool;
use std::collections::HashSet;

pub async fn get_daily_cards(
    pool: &PgPool,
    user_id: i32,
    target_date: NaiveDate,
    settings: &AppSettings,
) -> Result<Vec<DailyCardResponse>, AppError> {
    let mut tx = pool.begin().await?;

    // Serialize claiming per (user_id, target_date) so concurrent requests
    // return the exact same stamped rows instead of claiming duplicates.
    let lock_key = format!("daily_cards:{user_id}:{target_date}");
    sqlx::query("SELECT pg_advisory_xact_lock(hashtextextended($1, 0))")
        .bind(lock_key)
        .execute(&mut *tx)
        .await?;

    let mut returned_cards = Vec::new();

    // Fetch date-bound cards for the given date
    let date_cards = sqlx::query_as!(
        DailyCardResponse,
        r#"
        SELECT id, card_date, card_type, title, subtitle, thumbnail_media_item_id, payload
        FROM daily_card
        WHERE user_id = $1 AND card_date = $2
        "#,
        user_id,
        target_date
    )
    .fetch_all(&mut *tx)
    .await?;

    let existing_types: HashSet<String> = date_cards.iter().map(|c| c.card_type.clone()).collect();
    let date_card_ids: Vec<i32> = date_cards.iter().map(|c| c.id).collect();
    returned_cards.extend(date_cards);

    // Fetch non-date cards where shown = false
    let types: Vec<String> = sqlx::query_scalar!(
        "SELECT DISTINCT card_type FROM daily_card WHERE user_id = $1 AND card_date IS NULL AND shown = false",
        user_id
    )
    .fetch_all(&mut *tx)
    .await?;

    for card_type in types {
        if existing_types.contains(&card_type) {
            continue;
        }

        let policy = settings.daily_cards.dateless.get(&card_type).copied();
        let (chance, min, max) =
            policy.map_or((1.0, 1, 1), |p| (p.chance, p.min_cards, p.max_cards));

        if chance < 1.0 && rand::rng().random_range(0.0..1.0) > chance {
            continue;
        }

        let count = if min >= max {
            min
        } else {
            rand::rng().random_range(min..=max)
        };

        if count > 0 {
            let claimed_cards = sqlx::query_as!(
                DailyCardResponse,
                r#"
                UPDATE daily_card
                SET card_date = $4, shown = true, updated_at = now()
                WHERE id IN (
                    SELECT id FROM daily_card
                    WHERE user_id = $1
                      AND card_type = $2
                      AND card_date IS NULL
                      AND shown = false
                    ORDER BY created_at
                    LIMIT $3
                    FOR UPDATE SKIP LOCKED
                )
                RETURNING id, card_date, card_type, title, subtitle, thumbnail_media_item_id, payload
                "#,
                user_id,
                card_type,
                count as i64,
                target_date
            )
            .fetch_all(&mut *tx)
            .await?;

            returned_cards.extend(claimed_cards);
        }
    }

    // Mark only previously unshown date-bound cards as shown = true
    if !date_card_ids.is_empty() {
        sqlx::query!(
            "UPDATE daily_card SET shown = true, updated_at = now() WHERE id = ANY($1) AND shown = false",
            &date_card_ids
        )
        .execute(&mut *tx)
        .await?;
    }

    // Sort returned cards:
    // 1. on this day
    // 2. cluster
    // 3. person through the years
    // 4. location estimatr
    // 5. any future types
    returned_cards.sort_by_key(|card| match card.card_type.as_str() {
        "on_this_day" => 0,
        "cluster" => 1,
        "person_through_the_years" => 2,
        "estimatr" => 3,
        _ => 4,
    });

    tx.commit().await?;

    Ok(returned_cards)
}

pub async fn validate_media_items(
    pool: &PgPool,
    user_id: i32,
    media_item_ids: &[String],
) -> Result<Vec<String>, AppError> {
    let active_ids = sqlx::query_scalar!(
        "SELECT id FROM media_item WHERE user_id = $1 AND id = ANY($2) AND deleted = false",
        user_id,
        media_item_ids
    )
    .fetch_all(pool)
    .await?;

    Ok(active_ids)
}
