use crate::runner::context::test_context::TestContext;
use crate::test_helpers::login;
use color_eyre::eyre::Result;
use common_services::database::user_store::UserStore;
use common_types::dev_constants::EMAIL;
use common_types::pb::api::{SearchResponse, SearchSuggestionsResponse, SuggestionType};
use prost::Message;
use reqwest::StatusCode;
use serde_json::Value;
use std::io::Cursor;

const PERSON_ALICE_ID: &str = "ts9ap1aaaa";
const PERSON_BOB_ID: &str = "ts9ap2bbbb";
const CLUSTER_ALICE_ID: &str = "ts9ac1aaaa";
const CLUSTER_BOB_ID: &str = "ts9ac2bbbb";
const PERSON_ALICE_NAME: &str = "Phase9A Test Alice";
const PERSON_BOB_NAME: &str = "Phase9A Test Bob";
const LITERAL_TAG: &str = "100%_p9a_tag";
const WILDCARD_DECOY_TAG: &str = "100XYp9aZtag";

async fn cleanup_search_test_fixtures(pool: &sqlx::PgPool, va1_id: i64) -> Result<()> {
    sqlx::query("UPDATE visual_analysis SET deleted = false WHERE id = $1")
        .bind(va1_id)
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM object WHERE tag IN ($1, $2)")
        .bind(LITERAL_TAG)
        .bind(WILDCARD_DECOY_TAG)
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM face WHERE face_cluster_id IN ($1, $2)")
        .bind(CLUSTER_ALICE_ID)
        .bind(CLUSTER_BOB_ID)
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM face_cluster WHERE id IN ($1, $2)")
        .bind(CLUSTER_ALICE_ID)
        .bind(CLUSTER_BOB_ID)
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM person WHERE id IN ($1, $2)")
        .bind(PERSON_ALICE_ID)
        .bind(PERSON_BOB_ID)
        .execute(pool)
        .await?;
    Ok(())
}

#[allow(clippy::too_many_lines)]
pub async fn test_search_filters(context: &TestContext) -> Result<()> {
    // ARRANGE
    login(context).await?;
    let client = &context.http_client;
    let base_url = &context.settings.api.public_url;
    let url = format!("{base_url}/api/search");
    let user = UserStore::find_by_email(&context.pool, EMAIL)
        .await?
        .expect("dev user should exist");

    // --- TEST 1: Basic Search ---
    let res = client.get(&url).query(&[("query", "photo")]).send().await?;
    assert_eq!(res.status(), StatusCode::OK);
    let bytes = res.bytes().await?;
    let search_res = SearchResponse::decode(Cursor::new(bytes))?;
    assert!(
        !search_res.items.is_empty(),
        "Should return some items for basic search"
    );

    // --- TEST 2: Filter by Media Type (Photo) ---
    let res = client
        .get(&url)
        .query(&[("query", "photo"), ("mediaType", "photo")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let search_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    for item in &search_res.items {
        assert!(
            !item.is_video,
            "Item should not be a video when mediaType=photo"
        );
    }

    // --- TEST 3: Filter by Media Type (Video) ---
    let res = client
        .get(&url)
        .query(&[("query", "video"), ("mediaType", "video")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let search_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    for item in &search_res.items {
        assert!(item.is_video, "Item should be a video when mediaType=video");
    }

    // --- TEST 4: Sort by Date ---
    let res = client
        .get(&url)
        .query(&[("query", "photo"), ("sortBy", "date")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let search_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    assert_ne!(search_res.items, []);

    // --- TEST 5: Negative Query ---
    let res = client
        .get(&url)
        .query(&[("query", "dog"), ("negativeQuery", "cat")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);

    // --- TEST 6: Datetime Filter ---
    let res = client
        .get(&url)
        .query(&[
            ("query", "photo"),
            ("startDate", "2020-01-01T00:00:00Z"),
            ("endDate", "2030-01-01T00:00:00Z"),
        ])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);

    // --- TEST 7: Country Codes Filter ---
    let existing_country: Option<String> = sqlx::query_scalar(
        r"
        SELECT l.country_code
        FROM location l
        JOIN gps g ON g.location_id = l.id
        JOIN media_item mi ON mi.id = g.media_item_id
        WHERE mi.user_id = $1 AND mi.deleted = false
        LIMIT 1
        ",
    )
    .bind(user.id)
    .fetch_optional(&context.pool)
    .await?;
    let country_code = existing_country.as_deref().unwrap_or("NL");

    let res = client
        .get(&url)
        .query(&[("query", "photo"), ("countryCodes", country_code)])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let search_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    if existing_country.is_some() {
        let valid_country_ids: Vec<String> = sqlx::query_scalar(
            r"
            SELECT mi.id
            FROM media_item mi
            JOIN gps g ON g.media_item_id = mi.id
            JOIN location l ON l.id = g.location_id
            WHERE mi.user_id = $1 AND mi.deleted = false AND l.country_code = $2
            ",
        )
        .bind(user.id)
        .bind(country_code)
        .fetch_all(&context.pool)
        .await?;
        for item in &search_res.items {
            assert!(
                valid_country_ids.contains(&item.id),
                "Item {} should match countryCodes={country_code}",
                item.id
            );
        }

        // Filter-only countryCodes browse
        let res = client
            .get(&url)
            .query(&[("countryCodes", country_code)])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let filter_only_country = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(
            !filter_only_country.items.is_empty(),
            "Filter-only countryCodes should return matching items"
        );
        for item in &filter_only_country.items {
            assert!(
                valid_country_ids.contains(&item.id),
                "Filter-only item {} should match countryCodes={country_code}",
                item.id
            );
        }
    }

    // --- TEST 8: Empty & Filter-Only Search ---
    let res = client.get(&url).query(&[("query", "   ")]).send().await?;
    assert_eq!(res.status(), StatusCode::OK);
    let empty_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    assert!(
        empty_res.items.is_empty(),
        "Whitespace-only query without filters should return empty list"
    );

    let res = client
        .get(&url)
        .query(&[("query", "   "), ("mediaType", "photo")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let filter_only_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    assert!(
        !filter_only_res.items.is_empty(),
        "Filter-only photo search should return photos"
    );
    for item in &filter_only_res.items {
        assert!(!item.is_video, "Filter-only photo search returned a video");
    }

    // --- TEST 9: Search Filter Ranges (/api/search/params) ---
    let res = client
        .get(format!("{base_url}/api/search/params"))
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let params_json: Value = res.json().await?;
    assert!(params_json["availableMonths"].is_array());
    assert!(params_json["people"].is_array());
    assert!(params_json["countries"].is_array());

    // --- TEST 10: Random Suggestion (/api/search/suggestions/random) ---
    let res = client
        .get(format!("{base_url}/api/search/suggestions/random"))
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let random_text = res.text().await?;
    assert!(
        !(random_text.starts_with('"') && random_text.ends_with('"')),
        "Random suggestion should be plain text, not JSON-quoted: {random_text}"
    );

    // --- TEST 11: Find Similar (/api/search/media-items/{ids}) ---
    let res = client
        .get(format!("{base_url}/api/search/media-items/doesntexst"))
        .send()
        .await?;
    assert_eq!(
        res.status(),
        StatusCode::NOT_FOUND,
        "Missing embedding should return 404, not 500"
    );

    let va_rows: Vec<(i64, String)> = sqlx::query_as(
        r"
        SELECT va.id, va.media_item_id
        FROM visual_analysis va
        JOIN media_item mi ON mi.id = va.media_item_id
        WHERE va.user_id = $1 AND va.deleted = false AND mi.is_video = false
        ORDER BY va.media_item_id
        LIMIT 2
        ",
    )
    .bind(user.id)
    .fetch_all(&context.pool)
    .await?;
    assert!(
        va_rows.len() >= 2,
        "Expected at least two analyzed photos in test database"
    );
    let (va1_id, media1_id) = va_rows[0].clone();
    let (va2_id, media2_id) = va_rows[1].clone();

    let res = client
        .get(format!("{base_url}/api/search/media-items/{media1_id}"))
        .query(&[("query", ""), ("negativeQuery", "   ")])
        .send()
        .await?;
    assert_eq!(res.status(), StatusCode::OK);
    let similar_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
    assert!(
        similar_res.items.iter().all(|item| item.id != media1_id),
        "Find similar should exclude the seed media item"
    );

    // --- TEST 12: personIds + allFacesRequired, suggestions escaping & soft-delete filtering ---
    sqlx::query("INSERT INTO person (id, user_id, name) VALUES ($1, $2, $3), ($4, $2, $5)")
        .bind(PERSON_ALICE_ID)
        .bind(user.id)
        .bind(PERSON_ALICE_NAME)
        .bind(PERSON_BOB_ID)
        .bind(PERSON_BOB_NAME)
        .execute(&context.pool)
        .await?;
    sqlx::query(
        "INSERT INTO face_cluster (id, user_id, person_id) VALUES ($1, $2, $3), ($4, $2, $5)",
    )
    .bind(CLUSTER_ALICE_ID)
    .bind(user.id)
    .bind(PERSON_ALICE_ID)
    .bind(CLUSTER_BOB_ID)
    .bind(PERSON_BOB_ID)
    .execute(&context.pool)
    .await?;

    // Alice on both media1 and media2; Bob on media1 only
    sqlx::query(
        r"
        INSERT INTO face (visual_analysis_id, position_x, position_y, width, height, confidence, age, sex, embedding, face_cluster_id)
        VALUES
            ($1, 0.1, 0.1, 0.2, 0.2, 0.99, 30, 'F', array_fill(0.0::float4, ARRAY[512])::vector, $3),
            ($2, 0.1, 0.1, 0.2, 0.2, 0.99, 30, 'F', array_fill(0.0::float4, ARRAY[512])::vector, $3),
            ($1, 0.5, 0.1, 0.2, 0.2, 0.99, 30, 'M', array_fill(0.0::float4, ARRAY[512])::vector, $4)
        ",
    )
    .bind(va1_id)
    .bind(va2_id)
    .bind(CLUSTER_ALICE_ID)
    .bind(CLUSTER_BOB_ID)
    .execute(&context.pool)
    .await?;

    // Object tags to verify SQL LIKE wildcard escaping
    sqlx::query(
        r"
        INSERT INTO object (visual_analysis_id, position_x, position_y, width, height, confidence, tag)
        VALUES
            ($1, 0.1, 0.1, 0.2, 0.2, 0.9, $3),
            ($2, 0.1, 0.1, 0.2, 0.2, 0.9, $4)
        ",
    )
    .bind(va1_id)
    .bind(va2_id)
    .bind(LITERAL_TAG)
    .bind(WILDCARD_DECOY_TAG)
    .execute(&context.pool)
    .await?;

    let fixture_result: Result<()> = async {
        let pair_ids = format!("{PERSON_ALICE_ID},{PERSON_BOB_ID}");

        // OR semantics (allFacesRequired=false)
        let res = client
            .get(&url)
            .query(&[
                ("personIds", pair_ids.as_str()),
                ("allFacesRequired", "false"),
            ])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let or_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
        let or_ids: Vec<&str> = or_res.items.iter().map(|i| i.id.as_str()).collect();
        assert!(or_ids.contains(&media1_id.as_str()));
        assert!(or_ids.contains(&media2_id.as_str()));

        // AND semantics (allFacesRequired=true)
        let res = client
            .get(&url)
            .query(&[
                ("personIds", pair_ids.as_str()),
                ("allFacesRequired", "true"),
            ])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let and_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
        let and_ids: Vec<&str> = and_res.items.iter().map(|i| i.id.as_str()).collect();
        assert!(and_ids.contains(&media1_id.as_str()));
        assert!(!and_ids.contains(&media2_id.as_str()));

        // Suggestions return active person with PERSON type
        let res = client
            .get(format!("{base_url}/api/search/suggestions"))
            .query(&[("query", PERSON_ALICE_NAME)])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let sugg_res = SearchSuggestionsResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(sugg_res.suggestions.iter().any(|s| {
            s.suggestion_type == SuggestionType::Person as i32
                && s.id.as_deref() == Some(PERSON_ALICE_ID)
        }));

        // Suggestions escape LIKE wildcards (`%` and `_`)
        let res = client
            .get(format!("{base_url}/api/search/suggestions"))
            .query(&[("query", "100%_p9a")])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let wild_res = SearchSuggestionsResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(wild_res.suggestions.iter().any(|s| s.text == LITERAL_TAG));
        assert!(
            wild_res
                .suggestions
                .iter()
                .all(|s| s.text != WILDCARD_DECOY_TAG),
            "LIKE wildcards should be escaped in search suggestions"
        );

        // Soft-delete visual_analysis for media1 (only Bob + LITERAL_TAG live there)
        sqlx::query("UPDATE visual_analysis SET deleted = true WHERE id = $1")
            .bind(va1_id)
            .execute(&context.pool)
            .await?;

        let res = client
            .get(format!("{base_url}/api/search/suggestions"))
            .query(&[("query", PERSON_BOB_NAME)])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let bob_sugg = SearchSuggestionsResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(
            bob_sugg
                .suggestions
                .iter()
                .all(|s| s.id.as_deref() != Some(PERSON_BOB_ID)),
            "Soft-deleted person should not appear in suggestions"
        );

        let res = client
            .get(format!("{base_url}/api/search/suggestions"))
            .query(&[("query", "100%_p9a")])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let deleted_tag_sugg = SearchSuggestionsResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(
            deleted_tag_sugg
                .suggestions
                .iter()
                .all(|s| s.text != LITERAL_TAG),
            "Soft-deleted object tag should not appear in suggestions"
        );

        // Find similar on soft-deleted visual analysis returns 404
        let res = client
            .get(format!("{base_url}/api/search/media-items/{media1_id}"))
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::NOT_FOUND);

        // personIds filter excludes soft-deleted visual analysis
        let res = client
            .get(&url)
            .query(&[
                ("personIds", pair_ids.as_str()),
                ("allFacesRequired", "true"),
            ])
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let deleted_and_res = SearchResponse::decode(Cursor::new(res.bytes().await?))?;
        assert!(
            deleted_and_res
                .items
                .iter()
                .all(|item| item.id != media1_id),
            "Soft-deleted visual analysis should not match personIds filter"
        );

        // /api/search/params excludes people whose photos are all soft-deleted
        let res = client
            .get(format!("{base_url}/api/search/params"))
            .send()
            .await?;
        assert_eq!(res.status(), StatusCode::OK);
        let deleted_params: Value = res.json().await?;
        let people_arr = deleted_params["people"]
            .as_array()
            .expect("people should be an array");
        assert!(
            people_arr
                .iter()
                .all(|entry| entry[1].as_str() != Some(PERSON_BOB_ID)),
            "Soft-deleted-only person should be excluded from search/params"
        );
        assert!(
            people_arr
                .iter()
                .any(|entry| entry[1].as_str() == Some(PERSON_ALICE_ID)),
            "Person with remaining active photo should stay in search/params"
        );

        Ok(())
    }
    .await;

    cleanup_search_test_fixtures(&context.pool, va1_id).await?;
    fixture_result?;

    Ok(())
}
