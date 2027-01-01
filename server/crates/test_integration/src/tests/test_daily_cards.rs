use crate::runner::context::test_context::TestContext;
use crate::test_helpers::login;
use chrono::{NaiveDate, Utc};
use color_eyre::Result;
use common_services::api::daily_cards::service::{get_daily_cards, validate_media_items};
use common_types::dev_constants::EMAIL;
use sqlx::Row;

async fn test_user_id(context: &TestContext) -> Result<i32> {
    let row = sqlx::query("SELECT id FROM app_user WHERE email = $1")
        .bind(EMAIL)
        .fetch_one(&context.pool)
        .await?;
    Ok(row.get("id"))
}

async fn insert_card(
    context: &TestContext,
    user_id: i32,
    card_date: Option<NaiveDate>,
    card_type: &str,
    title: &str,
    shown: bool,
) -> Result<i32> {
    let row = sqlx::query(
        r#"
        INSERT INTO daily_card (user_id, card_date, card_type, title, payload, shown)
        VALUES ($1, $2, $3, $4, '{"mediaItems":[]}'::jsonb, $5)
        RETURNING id
        "#,
    )
    .bind(user_id)
    .bind(card_date)
    .bind(card_type)
    .bind(title)
    .bind(shown)
    .fetch_one(&context.pool)
    .await?;
    Ok(row.get("id"))
}

async fn clear_user_daily_cards(context: &TestContext, user_id: i32) -> Result<()> {
    sqlx::query("DELETE FROM daily_card WHERE user_id = $1")
        .bind(user_id)
        .execute(&context.pool)
        .await?;
    Ok(())
}

#[allow(clippy::too_many_lines)]
pub async fn test_daily_cards_concurrent_claim_and_order(context: &TestContext) -> Result<()> {
    login(context).await?;
    let user_id = test_user_id(context).await?;
    clear_user_daily_cards(context, user_id).await?;

    let target_date = NaiveDate::from_ymd_opt(2026, 7, 1).expect("valid date");

    // Seed dated cards in non-sorted order plus multiple unclaimed cluster cards
    let estimatr_id = insert_card(
        context,
        user_id,
        Some(target_date),
        "estimatr",
        "Estimatr",
        false,
    )
    .await?;
    let on_this_day_id = insert_card(
        context,
        user_id,
        Some(target_date),
        "on_this_day",
        "On This Day",
        false,
    )
    .await?;
    let person_id = insert_card(
        context,
        user_id,
        Some(target_date),
        "person_through_the_years",
        "Person",
        false,
    )
    .await?;

    // Unclaimed cluster cards
    let mut cluster_ids = Vec::new();
    for i in 0..5 {
        cluster_ids.push(
            insert_card(
                context,
                user_id,
                None,
                "cluster",
                &format!("Cluster {i}"),
                false,
            )
            .await?,
        );
    }

    // Use a deterministic single-card policy so both concurrent calls must agree on the exact same cluster
    let mut settings = context.settings.clone();
    if let Some(policy) = settings.daily_cards.dateless.get_mut("cluster") {
        policy.chance = 1.0;
        policy.min_cards = 1;
        policy.max_cards = 1;
    }

    // Fire two concurrent claims for the exact same (user_id, target_date)
    let (res_a, res_b) = tokio::join!(
        get_daily_cards(&context.pool, user_id, target_date, &settings),
        get_daily_cards(&context.pool, user_id, target_date, &settings),
    );
    let cards_a = res_a?;
    let cards_b = res_b?;

    let ids_a: Vec<i32> = cards_a.iter().map(|c| c.id).collect();
    let ids_b: Vec<i32> = cards_b.iter().map(|c| c.id).collect();
    assert_eq!(
        ids_a, ids_b,
        "concurrent requests must return identical card IDs"
    );

    // Verify expected sort order: on_this_day -> cluster -> person_through_the_years -> estimatr
    let types: Vec<&str> = cards_a.iter().map(|c| c.card_type.as_str()).collect();
    assert_eq!(
        types,
        vec![
            "on_this_day",
            "cluster",
            "person_through_the_years",
            "estimatr"
        ]
    );
    assert_eq!(cards_a[0].id, on_this_day_id);
    assert!(cluster_ids.contains(&cards_a[1].id));
    assert_eq!(cards_a[1].card_date, Some(target_date));
    assert_eq!(cards_a[2].id, person_id);
    assert_eq!(cards_a[3].id, estimatr_id);

    // Repeat read must return the same cards without claiming additional clusters
    let cards_c = get_daily_cards(&context.pool, user_id, target_date, &settings).await?;
    let ids_c: Vec<i32> = cards_c.iter().map(|c| c.id).collect();
    assert_eq!(ids_c, ids_a);

    let claimed_cluster_count: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM daily_card WHERE user_id = $1 AND card_type = 'cluster' AND card_date = $2",
    )
    .bind(user_id)
    .bind(target_date)
    .fetch_one(&context.pool)
    .await?;
    assert_eq!(claimed_cluster_count, 1);

    // Simulate cluster_card.rs cleanup predicate: must preserve claimed cards
    sqlx::query(
        "DELETE FROM daily_card WHERE user_id = $1 AND card_type = 'cluster' AND card_date IS NULL AND shown = false",
    )
    .bind(user_id)
    .execute(&context.pool)
    .await?;

    let still_present: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM daily_card WHERE user_id = $1 AND card_type = 'cluster' AND card_date = $2",
    )
    .bind(user_id)
    .bind(target_date)
    .fetch_one(&context.pool)
    .await?;
    assert_eq!(
        still_present, 1,
        "claimed cluster card must survive regeneration cleanup"
    );

    clear_user_daily_cards(context, user_id).await?;
    Ok(())
}

pub async fn test_daily_cards_chance_miss_and_validate_media(context: &TestContext) -> Result<()> {
    login(context).await?;
    let user_id = test_user_id(context).await?;
    clear_user_daily_cards(context, user_id).await?;

    let target_date = Utc::now().naive_utc().date();
    let person_card_id = insert_card(
        context,
        user_id,
        None,
        "person_through_the_years",
        "Years",
        false,
    )
    .await?;

    // Force a chance miss (0.0) first: must not stamp or hide the row
    let mut miss_settings = context.settings.clone();
    if let Some(policy) = miss_settings
        .daily_cards
        .dateless
        .get_mut("person_through_the_years")
    {
        policy.chance = 0.0;
    }
    let first = get_daily_cards(&context.pool, user_id, target_date, &miss_settings).await?;
    assert!(first.is_empty());

    // Subsequent roll with chance = 1.0 must still be able to claim the row
    let mut hit_settings = context.settings.clone();
    if let Some(policy) = hit_settings
        .daily_cards
        .dateless
        .get_mut("person_through_the_years")
    {
        policy.chance = 1.0;
    }
    let second = get_daily_cards(&context.pool, user_id, target_date, &hit_settings).await?;
    assert_eq!(second.len(), 1);
    assert_eq!(second[0].id, person_card_id);
    assert_eq!(second[0].card_date, Some(target_date));

    // validate_media_items must exclude soft-deleted items
    let row =
        sqlx::query("SELECT id FROM media_item WHERE user_id = $1 AND deleted = false LIMIT 2")
            .bind(user_id)
            .fetch_all(&context.pool)
            .await?;
    if row.len() == 2 {
        let active_id: String = row[0].get("id");
        let binned_id: String = row[1].get("id");

        sqlx::query("UPDATE media_item SET deleted = true WHERE id = $1")
            .bind(&binned_id)
            .execute(&context.pool)
            .await?;

        let valid = validate_media_items(
            &context.pool,
            user_id,
            &[active_id.clone(), binned_id.clone()],
        )
        .await?;

        sqlx::query("UPDATE media_item SET deleted = false WHERE id = $1")
            .bind(&binned_id)
            .execute(&context.pool)
            .await?;

        assert_eq!(valid, vec![active_id]);
    }

    clear_user_daily_cards(context, user_id).await?;
    Ok(())
}
