use crate::runner::context::test_context::TestContext;
use crate::test_helpers::login;
use color_eyre::Result;
use color_eyre::eyre::{ContextCompat, ensure};
use common_services::api::album::interfaces::{
    AddCollaboratorRequest, CreateAlbumRequest, MediaItemWithAlbums,
};
use common_services::api::auth::hashing::hash_password;
use common_services::api::auth::interfaces::LoginUser;
use common_services::database::album::album::Album;
use common_services::database::album::album::AlbumRole;
use common_services::database::app_user::UserRole;
use common_services::database::person_store::PersonStore;
use common_services::database::user_store::UserStore;
use common_types::dev_constants::{EMAIL, PASSWORD};
use common_types::pb::api::{FullPersonMediaResponse, ListPeopleResponse};
use prost::Message;
use reqwest::StatusCode;
use reqwest::cookie::Jar;
use reqwest::header::{CACHE_CONTROL, LOCATION};
use reqwest::redirect::Policy;
use serde_json::{Value, json};
use std::io::Cursor;
use std::sync::Arc;

async fn cleanup_phase8a(pool: &sqlx::PgPool) -> Result<()> {
    sqlx::query("DELETE FROM album WHERE name LIKE $1")
        .bind("Phase 8A%")
        .execute(pool)
        .await?;
    sqlx::query(
        "DELETE FROM person WHERE id LIKE $1 OR id IN (SELECT person_id FROM face_cluster WHERE id LIKE $1)",
    )
    .bind("t8a%")
    .execute(pool)
    .await?;
    sqlx::query("DELETE FROM media_item WHERE id LIKE $1")
        .bind("t8a%")
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM deleted_media_item WHERE media_item_id LIKE $1")
        .bind("t8a%")
        .execute(pool)
        .await?;
    sqlx::query("DELETE FROM app_user WHERE email LIKE $1")
        .bind("phase8a-%")
        .execute(pool)
        .await?;
    Ok(())
}

async fn owner_id(pool: &sqlx::PgPool) -> Result<i32> {
    Ok(
        sqlx::query_scalar("SELECT id FROM app_user WHERE email = $1")
            .bind(EMAIL)
            .fetch_one(pool)
            .await?,
    )
}

async fn create_media_item(pool: &sqlx::PgPool, id: &str, user_id: i32) -> Result<()> {
    sqlx::query(
        r"
        INSERT INTO media_item
            (id, user_id, hash, relative_path, filename, width, height, is_video,
             taken_at_local, sort_timestamp, use_panorama_viewer)
        VALUES
            ($1, $2, $3, $4, $5, 100, 100, false,
             TIMESTAMP '2024-01-01 12:00:00', TIMESTAMPTZ '2024-01-01 12:00:00Z', false)
        ",
    )
    .bind(id)
    .bind(user_id)
    .bind(format!("phase8a-hash-{id}"))
    .bind(format!("phase8a/{id}.jpg"))
    .bind(format!("{id}.jpg"))
    .execute(pool)
    .await?;

    sqlx::query(
        "INSERT INTO time (media_item_id, source_details, source_confidence) VALUES ($1, 'test', 'test')",
    )
    .bind(id)
    .execute(pool)
    .await?;
    sqlx::query(
        r"
        INSERT INTO media_features
            (media_item_id, mime_type, size_bytes, is_motion_photo, is_hdr, is_burst,
             is_nightsight, is_timelapse, exif)
        VALUES ($1, 'image/jpeg', 1, false, false, false, false, false, '{}'::jsonb)
        ",
    )
    .bind(id)
    .execute(pool)
    .await?;
    sqlx::query("INSERT INTO camera_settings (media_item_id) VALUES ($1)")
        .bind(id)
        .execute(pool)
        .await?;
    Ok(())
}

async fn seed_person(
    pool: &sqlx::PgPool,
    id: &str,
    user_id: i32,
    name: Option<&str>,
) -> Result<()> {
    sqlx::query("INSERT INTO person (id, user_id, name) VALUES ($1, $2, $3)")
        .bind(id)
        .bind(user_id)
        .bind(name)
        .execute(pool)
        .await?;
    Ok(())
}

async fn seed_cluster(pool: &sqlx::PgPool, id: &str, user_id: i32, person_id: &str) -> Result<()> {
    sqlx::query("INSERT INTO face_cluster (id, user_id, person_id) VALUES ($1, $2, $3)")
        .bind(id)
        .bind(user_id)
        .bind(person_id)
        .execute(pool)
        .await?;
    Ok(())
}

async fn set_cover(pool: &sqlx::PgPool, person_id: &str, cluster_id: &str) -> Result<()> {
    sqlx::query("UPDATE person SET face_thumb_id = $1 WHERE id = $2")
        .bind(cluster_id)
        .bind(person_id)
        .execute(pool)
        .await?;
    Ok(())
}

async fn seed_visual_analysis(
    pool: &sqlx::PgPool,
    user_id: i32,
    media_item_id: &str,
    deleted: bool,
) -> Result<i64> {
    let id: i64 = sqlx::query_scalar(
        r"
        INSERT INTO visual_analysis (user_id, media_item_id, embedding, percentage, deleted)
        SELECT $1, $2, array_fill(0::real, ARRAY[768])::vector,
               COALESCE(MAX(percentage), 0) + 1, $3
        FROM visual_analysis
        WHERE media_item_id = $2
        RETURNING id
        ",
    )
    .bind(user_id)
    .bind(media_item_id)
    .bind(deleted)
    .fetch_one(pool)
    .await?;
    sqlx::query(
        r"
        INSERT INTO color
            (visual_analysis_id, prominent_colors, average_hue, average_saturation,
             average_lightness, histogram)
        VALUES ($1, '{}', 0, 0, 0, '{}'::jsonb)
        ",
    )
    .bind(id)
    .execute(pool)
    .await?;
    sqlx::query(
        r"
        INSERT INTO measured_quality
            (visual_analysis_id, blurriness, noisiness, exposure, accidentalness, weighted_score)
        VALUES ($1, 0, 0, 0, 0, 0)
        ",
    )
    .bind(id)
    .execute(pool)
    .await?;
    Ok(id)
}

async fn seed_face_on_analysis(
    pool: &sqlx::PgPool,
    visual_analysis_id: i64,
    cluster_id: &str,
) -> Result<()> {
    sqlx::query(
        r"
        INSERT INTO face (
            visual_analysis_id, position_x, position_y, width, height,
            confidence, age, sex, embedding, face_cluster_id
        )
        VALUES ($1, 0.1, 0.1, 0.2, 0.2, 0.99, 30, 'female',
                array_fill(0::real, ARRAY[512])::vector, $2)
        ",
    )
    .bind(visual_analysis_id)
    .bind(cluster_id)
    .execute(pool)
    .await?;
    Ok(())
}

async fn seed_face(
    pool: &sqlx::PgPool,
    user_id: i32,
    media_item_id: &str,
    cluster_id: &str,
    deleted: bool,
) -> Result<()> {
    let analysis_id = seed_visual_analysis(pool, user_id, media_item_id, deleted).await?;
    seed_face_on_analysis(pool, analysis_id, cluster_id).await
}

async fn create_user(pool: &sqlx::PgPool, email: &str, name: &str) -> Result<i32> {
    let hashed = hash_password(PASSWORD.as_bytes())?;
    let user = UserStore::create(pool, email, name, &hashed, UserRole::User, None).await?;
    Ok(user.id)
}

async fn login_client(base_url: &str, email: &str) -> Result<reqwest::Client> {
    let jar = Arc::new(Jar::default());
    let client = reqwest::Client::builder().cookie_provider(jar).build()?;
    let response = client
        .post(format!("{base_url}/api/auth/login"))
        .json(&LoginUser {
            email: email.to_owned(),
            password: PASSWORD.to_owned(),
        })
        .send()
        .await?;
    ensure!(
        response.status() == StatusCode::OK,
        "login failed for {email}"
    );
    Ok(client)
}

#[allow(clippy::too_many_lines)]
pub async fn test_get_full_item_people(context: &TestContext) -> Result<()> {
    cleanup_phase8a(&context.pool).await?;
    login(context).await?;
    let base_url = &context.settings.api.public_url;
    let client = &context.http_client;
    let user_id = owner_id(&context.pool).await?;

    let media_id = "t8ami00001";
    let zero_face_id = "t8ami00002";
    let other_item_id = "t8ami00003";
    let soft_delete_id = "t8ami00004";
    create_media_item(&context.pool, media_id, user_id).await?;
    create_media_item(&context.pool, zero_face_id, user_id).await?;
    create_media_item(&context.pool, other_item_id, user_id).await?;
    create_media_item(&context.pool, soft_delete_id, user_id).await?;

    // Named people are ordered case-insensitively by trimmed name, not by id.
    seed_person(&context.pool, "t8ap00001", user_id, Some("Zoe")).await?;
    seed_cluster(&context.pool, "t8ac00001", user_id, "t8ap00001").await?;
    seed_cluster(&context.pool, "t8ac00002", user_id, "t8ap00001").await?;
    set_cover(&context.pool, "t8ap00001", "t8ac00001").await?;
    let zoe_analysis = seed_visual_analysis(&context.pool, user_id, media_id, false).await?;
    seed_face_on_analysis(&context.pool, zoe_analysis, "t8ac00001").await?;
    seed_face_on_analysis(&context.pool, zoe_analysis, "t8ac00002").await?;

    seed_person(&context.pool, "t8ap00005", user_id, Some("alice")).await?;
    seed_cluster(&context.pool, "t8ac00003", user_id, "t8ap00005").await?;
    seed_face(&context.pool, user_id, media_id, "t8ac00003", false).await?;

    seed_person(&context.pool, "t8ap00003", user_id, None).await?;
    seed_cluster(&context.pool, "t8ac00004", user_id, "t8ap00003").await?;
    seed_face(&context.pool, user_id, media_id, "t8ac00004", false).await?;

    seed_person(&context.pool, "t8ap00004", user_id, None).await?;
    seed_cluster(&context.pool, "t8ac00005", user_id, "t8ap00004").await?;
    seed_face(&context.pool, user_id, media_id, "t8ac00005", false).await?;

    // A deleted analysis on the same item must not contribute a person.
    seed_person(&context.pool, "t8ap00006", user_id, Some("Deleted")).await?;
    seed_cluster(&context.pool, "t8ac00006", user_id, "t8ap00006").await?;
    seed_face(&context.pool, user_id, media_id, "t8ac00006", true).await?;

    // A person belonging to another user, even with a face on this item, must be excluded.
    let other_user_id = create_user(&context.pool, "phase8a-collab@example.com", "Other").await?;
    seed_person(
        &context.pool,
        "t8ap00007",
        other_user_id,
        Some("Other User"),
    )
    .await?;
    seed_cluster(&context.pool, "t8ac00007", other_user_id, "t8ap00007").await?;
    seed_face(&context.pool, user_id, media_id, "t8ac00007", false).await?;

    // A person only seen on a different item must not leak into this item's people.
    seed_person(&context.pool, "t8ap00008", user_id, Some("Other Item")).await?;
    seed_cluster(&context.pool, "t8ac00008", user_id, "t8ap00008").await?;
    seed_face(&context.pool, user_id, other_item_id, "t8ac00008", false).await?;

    // A separate item with a person exercises soft-delete and restore behavior.
    seed_person(&context.pool, "t8ap00009", user_id, Some("Trash Person")).await?;
    seed_cluster(&context.pool, "t8ac00009", user_id, "t8ap00009").await?;
    seed_face(&context.pool, user_id, soft_delete_id, "t8ac00009", false).await?;

    let item_url = format!("{base_url}/api/photos/{media_id}/item");
    let response = client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let raw: Value = response.json().await?;
    let people = raw
        .get("people")
        .and_then(Value::as_array)
        .context("item response must have a people array")?;
    assert_eq!(people.len(), 4);
    for person in people {
        ensure!(person.get("id").is_some(), "missing id key");
        ensure!(person.get("name").is_some(), "missing name key");
        ensure!(
            person.get("face_thumb_id").is_some(),
            "missing face_thumb_id key"
        );
        ensure!(
            person.get("faceThumbId").is_none(),
            "face_thumb_id must stay snake_case"
        );
        ensure!(
            person.get("face_cluster_ids").is_none(),
            "cluster ids must not be exposed in item people"
        );
    }
    assert_eq!(people[0]["id"], "t8ap00005");
    assert_eq!(people[0]["name"], "alice");
    assert!(people[0]["face_thumb_id"].is_null());
    assert_eq!(people[1]["id"], "t8ap00001");
    assert_eq!(people[1]["name"], "Zoe");
    assert_eq!(people[1]["face_thumb_id"], "t8ac00001");
    assert_eq!(people[2]["id"], "t8ap00003");
    assert!(people[2]["name"].is_null());
    assert_eq!(people[3]["id"], "t8ap00004");
    assert!(people[3]["name"].is_null());

    let item: MediaItemWithAlbums = serde_json::from_value(raw)?;
    assert_eq!(item.people.len(), 4);
    assert_eq!(item.media_item.id, media_id);

    // A photo with no faces returns an empty people array.
    let response = client
        .get(format!("{base_url}/api/photos/{zero_face_id}/item"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let zero_item: MediaItemWithAlbums = response.json().await?;
    assert_eq!(zero_item.people.len(), 0);

    // A collaborator viewing the unowned shared item sees no people refs.
    let album: Album = client
        .post(format!("{base_url}/api/album"))
        .json(&CreateAlbumRequest {
            name: "Phase 8A Shared Album".to_string(),
            description: None,
            is_public: false,
            media_item_ids: vec![media_id.to_string()],
        })
        .send()
        .await?
        .json()
        .await?;
    let response = client
        .post(format!("{base_url}/api/album/{}/collaborators", album.id))
        .json(&AddCollaboratorRequest {
            user_id: other_user_id,
            role: AlbumRole::Viewer,
        })
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let collaborator_client = login_client(base_url, "phase8a-collab@example.com").await?;
    let response = collaborator_client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let raw: Value = response.json().await?;
    assert_eq!(raw["people"], json!([]));
    let collaborator_item: MediaItemWithAlbums = serde_json::from_value(raw)?;
    assert_eq!(collaborator_item.people.len(), 0);

    // Soft-deleted items viewed in Bin return people: [] and recover after restore.
    let soft_delete_url = format!("{base_url}/api/photos/{soft_delete_id}/item");
    let response = client.get(&soft_delete_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let live: MediaItemWithAlbums = response.json().await?;
    assert_eq!(live.people.len(), 1);

    let response = client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&json!({ "ids": [soft_delete_id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let response = client.get(&soft_delete_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let raw: Value = response.json().await?;
    assert_eq!(raw["people"], json!([]));

    let response = client
        .post(format!("{base_url}/api/trash/restore"))
        .json(&json!({ "ids": [soft_delete_id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let response = client.get(&soft_delete_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let restored: MediaItemWithAlbums = response.json().await?;
    assert_eq!(restored.people.len(), 1);

    cleanup_phase8a(&context.pool).await?;
    Ok(())
}

#[allow(clippy::too_many_lines)]
pub async fn test_person_store_soft_delete_counts(context: &TestContext) -> Result<()> {
    cleanup_phase8a(&context.pool).await?;
    login(context).await?;
    let base_url = &context.settings.api.public_url;
    let pool = &context.pool;
    let user_id = owner_id(pool).await?;

    let item_a = "t8ami00010";
    let item_b = "t8ami00011";
    let item_c = "t8ami00012";
    create_media_item(pool, item_a, user_id).await?;
    create_media_item(pool, item_b, user_id).await?;
    create_media_item(pool, item_c, user_id).await?;

    seed_person(pool, "t8ap00010", user_id, Some("Count Person")).await?;
    seed_cluster(pool, "t8ac00010", user_id, "t8ap00010").await?;
    seed_face(pool, user_id, item_a, "t8ac00010", false).await?;
    seed_face(pool, user_id, item_b, "t8ac00010", false).await?;

    seed_person(pool, "t8ap00011", user_id, Some("Deleted Only")).await?;
    seed_cluster(pool, "t8ac00011", user_id, "t8ap00011").await?;
    seed_face(pool, user_id, item_c, "t8ac00011", false).await?;

    seed_person(pool, "t8ap00012", user_id, Some("Zero Person")).await?;

    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    let count_person = people
        .iter()
        .find(|p| p.id == "t8ap00010")
        .context("count person missing from list")?;
    assert_eq!(count_person.photo_count, 2);
    assert_eq!(count_person.face_cluster_ids, vec!["t8ac00010".to_owned()]);
    let deleted_only = people
        .iter()
        .find(|p| p.id == "t8ap00011")
        .context("deleted-only person missing from list")?;
    assert_eq!(deleted_only.photo_count, 1);
    let zero_person = people
        .iter()
        .find(|p| p.id == "t8ap00012")
        .context("zero-photo person missing from list")?;
    assert_eq!(zero_person.photo_count, 0);
    assert_eq!(zero_person.face_cluster_ids.len(), 0);

    let found = PersonStore::find_by_id(pool, "t8ap00010", user_id)
        .await?
        .context("count person not found by id")?;
    assert_eq!(found.photo_count, 2);
    let zero_found = PersonStore::find_by_id(pool, "t8ap00012", user_id)
        .await?
        .context("zero person not found by id")?;
    assert_eq!(zero_found.photo_count, 0);
    assert!(
        PersonStore::find_by_id(pool, "t8ap00010", user_id + 999)
            .await?
            .is_none()
    );

    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00010", user_id)
            .await?
            .len(),
        2
    );
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00011", user_id)
            .await?
            .len(),
        1
    );
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00012", user_id)
            .await?
            .len(),
        0
    );

    // Soft-deleting an item drops it from counts while keeping the person listed.
    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&json!({ "ids": [item_c] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    let deleted_only = people
        .iter()
        .find(|p| p.id == "t8ap00011")
        .context("deleted-only person dropped after soft-delete")?;
    assert_eq!(deleted_only.photo_count, 0);
    let found = PersonStore::find_by_id(pool, "t8ap00011", user_id)
        .await?
        .context("deleted-only person missing by id")?;
    assert_eq!(found.photo_count, 0);
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00011", user_id)
            .await?
            .len(),
        0
    );

    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&json!({ "ids": [item_a] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let found = PersonStore::find_by_id(pool, "t8ap00010", user_id)
        .await?
        .context("count person missing after soft-delete")?;
    assert_eq!(found.photo_count, 1);
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00010", user_id)
            .await?
            .len(),
        1
    );

    let response = context
        .http_client
        .post(format!("{base_url}/api/trash/restore"))
        .json(&json!({ "ids": [item_a, item_c] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let restored = PersonStore::find_by_id(pool, "t8ap00010", user_id)
        .await?
        .context("count person missing after restore")?;
    assert_eq!(restored.photo_count, 2);
    let restored_deleted = PersonStore::find_by_id(pool, "t8ap00011", user_id)
        .await?
        .context("deleted-only person missing after restore")?;
    assert_eq!(restored_deleted.photo_count, 1);

    // Merged and unmerged people keep counts in sync with get_person_media_items.
    seed_person(pool, "t8ap00020", user_id, Some("Merge Source")).await?;
    seed_cluster(pool, "t8ac00020", user_id, "t8ap00020").await?;
    set_cover(pool, "t8ap00020", "t8ac00020").await?;
    seed_face(pool, user_id, item_a, "t8ac00020", false).await?;

    seed_person(pool, "t8ap00021", user_id, Some("Merge Target")).await?;
    seed_cluster(pool, "t8ac00021", user_id, "t8ap00021").await?;
    set_cover(pool, "t8ap00021", "t8ac00021").await?;
    seed_face(pool, user_id, item_a, "t8ac00021", false).await?;
    seed_face(pool, user_id, item_b, "t8ac00021", false).await?;

    PersonStore::merge(pool, "t8ap00020", "t8ap00021").await?;
    assert!(
        PersonStore::find_by_id(pool, "t8ap00021", user_id)
            .await?
            .is_none()
    );
    let merged = PersonStore::find_by_id(pool, "t8ap00020", user_id)
        .await?
        .context("merged person missing")?;
    assert_eq!(merged.name.as_deref(), Some("Merge Source"));
    assert_eq!(merged.face_thumb_id.as_deref(), Some("t8ac00020"));
    assert_eq!(
        merged.face_cluster_ids,
        vec!["t8ac00020".to_owned(), "t8ac00021".to_owned()]
    );
    assert_eq!(merged.photo_count, 2);
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00020", user_id)
            .await?
            .len(),
        2
    );

    PersonStore::unmerge(pool, &merged, user_id).await?;
    let kept = PersonStore::find_by_id(pool, "t8ap00020", user_id)
        .await?
        .context("unmerged person missing")?;
    assert_eq!(kept.name.as_deref(), Some("Merge Source"));
    assert_eq!(kept.face_thumb_id.as_deref(), Some("t8ac00020"));
    assert_eq!(kept.face_cluster_ids, vec!["t8ac00020".to_owned()]);
    assert_eq!(kept.photo_count, 1);
    assert_eq!(
        PersonStore::get_person_media_items(pool, "t8ap00020", user_id)
            .await?
            .len(),
        1
    );

    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    let split = people
        .iter()
        .find(|p| p.face_cluster_ids == vec!["t8ac00021".to_owned()])
        .context("new person for split cluster missing")?;
    assert!(split.name.is_none());
    assert_eq!(split.face_thumb_id.as_deref(), Some("t8ac00021"));
    assert_eq!(split.photo_count, 2);
    assert_eq!(
        PersonStore::get_person_media_items(pool, &split.id, user_id)
            .await?
            .len(),
        2
    );

    cleanup_phase8a(pool).await?;
    Ok(())
}

#[allow(clippy::too_many_lines)]
pub async fn test_people_api_semantics(context: &TestContext) -> Result<()> {
    cleanup_phase8a(&context.pool).await?;
    login(context).await?;
    let base_url = &context.settings.api.public_url;
    let client = &context.http_client;
    let pool = &context.pool;
    let user_id = owner_id(pool).await?;

    let media_id = "t8ami00020";
    create_media_item(pool, media_id, user_id).await?;

    seed_person(pool, "t8ap00030", user_id, Some("Ada")).await?;
    seed_cluster(pool, "t8ac00030", user_id, "t8ap00030").await?;
    set_cover(pool, "t8ap00030", "t8ac00030").await?;
    seed_face(pool, user_id, media_id, "t8ac00030", false).await?;

    seed_person(pool, "t8ap00038", user_id, Some("Patch Me")).await?;
    seed_cluster(pool, "t8ac00070", user_id, "t8ap00038").await?;
    seed_cluster(pool, "t8ac00071", user_id, "t8ap00038").await?;

    seed_person(pool, "t8ap00031", user_id, Some("Source")).await?;
    seed_cluster(pool, "t8ac00031", user_id, "t8ap00031").await?;
    set_cover(pool, "t8ap00031", "t8ac00031").await?;

    seed_person(pool, "t8ap00032", user_id, Some("Target")).await?;
    seed_cluster(pool, "t8ac00032", user_id, "t8ap00032").await?;
    set_cover(pool, "t8ap00032", "t8ac00032").await?;

    seed_person(pool, "t8ap00033", user_id, None).await?;
    seed_cluster(pool, "t8ac00033", user_id, "t8ap00033").await?;

    seed_person(pool, "t8ap00034", user_id, Some("Target Name")).await?;
    seed_cluster(pool, "t8ac00034", user_id, "t8ap00034").await?;
    set_cover(pool, "t8ap00034", "t8ac00034").await?;

    seed_person(pool, "t8ap00035", user_id, Some("Self Merge")).await?;
    seed_cluster(pool, "t8ac00035", user_id, "t8ap00035").await?;

    seed_person(pool, "t8ap00040", user_id, Some("Splitter")).await?;
    seed_cluster(pool, "t8ac00041", user_id, "t8ap00040").await?;
    seed_cluster(pool, "t8ac00042", user_id, "t8ap00040").await?;
    seed_cluster(pool, "t8ac00043", user_id, "t8ap00040").await?;
    set_cover(pool, "t8ap00040", "t8ac00042").await?;

    seed_person(pool, "t8ap00041", user_id, Some("Null Cover")).await?;
    seed_cluster(pool, "t8ac00051", user_id, "t8ap00041").await?;
    seed_cluster(pool, "t8ac00052", user_id, "t8ap00041").await?;

    seed_person(pool, "t8ap00042", user_id, Some("Single")).await?;
    seed_cluster(pool, "t8ac00061", user_id, "t8ap00042").await?;
    set_cover(pool, "t8ap00042", "t8ac00061").await?;

    // Insert out of order to prove the thumbnail fallback sorts by cluster id.
    seed_person(pool, "t8ap00043", user_id, None).await?;
    seed_cluster(pool, "t8ac00082", user_id, "t8ap00043").await?;
    seed_cluster(pool, "t8ac00081", user_id, "t8ap00043").await?;

    seed_person(pool, "t8ap00044", user_id, None).await?;

    let other_user_id = create_user(pool, "phase8a-other@example.com", "Other").await?;
    seed_person(pool, "t8ap00050", other_user_id, Some("Other")).await?;
    seed_cluster(pool, "t8ac00080", other_user_id, "t8ap00050").await?;

    // --- GET /api/people ---
    let response = client.get(format!("{base_url}/api/people")).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let people = ListPeopleResponse::decode(Cursor::new(response.bytes().await?))?;
    let ada = people
        .people
        .iter()
        .find(|p| p.id == "t8ap00030")
        .context("Ada missing from people list")?;
    assert_eq!(ada.name.as_deref(), Some("Ada"));
    assert_eq!(ada.photo_count, 1);
    assert_eq!(ada.face_thumb_id.as_deref(), Some("t8ac00030"));
    assert_eq!(ada.face_cluster_ids, vec!["t8ac00030".to_owned()]);
    assert!(
        !people.people.iter().any(|p| p.id == "t8ap00050"),
        "other user's person must not be listed"
    );

    // --- GET /api/people/{id} ---
    let response = client
        .get(format!("{base_url}/api/people/t8ap00030"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let full = FullPersonMediaResponse::decode(Cursor::new(response.bytes().await?))?;
    let full_person = full.person.context("person missing from full response")?;
    assert_eq!(full_person.id, "t8ap00030");
    assert_eq!(full_person.photo_count, 1);
    assert_eq!(full.items.len(), 1);

    // --- PATCH omit / set / clear ---
    let patch_url = format!("{base_url}/api/people/t8ap00038");
    let response = client
        .patch(&patch_url)
        .json(&json!({ "name": "Renamed" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let person = PersonStore::find_by_id(pool, "t8ap00038", user_id)
        .await?
        .context("patched person missing")?;
    assert_eq!(person.name.as_deref(), Some("Renamed"));
    assert!(person.face_thumb_id.is_none());

    let response = client
        .patch(&patch_url)
        .json(&json!({ "faceThumbId": "t8ac00071" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let person = PersonStore::find_by_id(pool, "t8ap00038", user_id)
        .await?
        .context("patched person missing")?;
    assert_eq!(person.name.as_deref(), Some("Renamed"));
    assert_eq!(person.face_thumb_id.as_deref(), Some("t8ac00071"));

    let response = client.patch(&patch_url).json(&json!({})).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let person = PersonStore::find_by_id(pool, "t8ap00038", user_id)
        .await?
        .context("patched person missing")?;
    assert_eq!(person.name.as_deref(), Some("Renamed"));
    assert_eq!(person.face_thumb_id.as_deref(), Some("t8ac00071"));

    let response = client
        .patch(&patch_url)
        .json(&json!({ "name": null }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let person = PersonStore::find_by_id(pool, "t8ap00038", user_id)
        .await?
        .context("patched person missing")?;
    assert!(person.name.is_none());
    assert_eq!(person.face_thumb_id.as_deref(), Some("t8ac00071"));

    let response = client
        .patch(&patch_url)
        .json(&json!({ "faceThumbId": null }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let person = PersonStore::find_by_id(pool, "t8ap00038", user_id)
        .await?
        .context("patched person missing")?;
    assert!(person.name.is_none());
    assert!(person.face_thumb_id.is_none());

    // --- Cross-user IDs and auth ---
    let response = client
        .get(format!("{base_url}/api/people/t8ap00050"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = client
        .patch(format!("{base_url}/api/people/t8ap00050"))
        .json(&json!({ "name": "Hijack" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = client
        .post(format!("{base_url}/api/people/t8ap00050/unmerge"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = client
        .post(format!("{base_url}/api/people/t8ap00030/merge"))
        .json(&json!({ "targetPersonId": "t8ap00050" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = client
        .get(format!("{base_url}/api/people/t8ap00050/media-item-id"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);

    let anonymous = reqwest::Client::new();
    let response = anonymous
        .get(format!("{base_url}/api/people"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);

    // --- Merge precedence ---
    let response = client
        .post(format!("{base_url}/api/people/t8ap00031/merge"))
        .json(&json!({ "targetPersonId": "t8ap00032" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    assert!(
        PersonStore::find_by_id(pool, "t8ap00032", user_id)
            .await?
            .is_none()
    );
    let merged = PersonStore::find_by_id(pool, "t8ap00031", user_id)
        .await?
        .context("merge source missing")?;
    assert_eq!(merged.name.as_deref(), Some("Source"));
    assert_eq!(merged.face_thumb_id.as_deref(), Some("t8ac00031"));
    assert_eq!(
        merged.face_cluster_ids,
        vec!["t8ac00031".to_owned(), "t8ac00032".to_owned()]
    );

    let response = client
        .post(format!("{base_url}/api/people/t8ap00033/merge"))
        .json(&json!({ "targetPersonId": "t8ap00034" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let merged = PersonStore::find_by_id(pool, "t8ap00033", user_id)
        .await?
        .context("merge source missing")?;
    assert_eq!(merged.name.as_deref(), Some("Target Name"));
    assert_eq!(merged.face_thumb_id.as_deref(), Some("t8ac00034"));

    let response = client
        .post(format!("{base_url}/api/people/t8ap00035/merge"))
        .json(&json!({ "targetPersonId": "t8ap00035" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    assert!(
        PersonStore::find_by_id(pool, "t8ap00035", user_id)
            .await?
            .is_some()
    );
    let response = client
        .post(format!("{base_url}/api/people/t8ap99999/merge"))
        .json(&json!({ "targetPersonId": "t8ap99999" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);

    // --- Unmerge keeps the cover cluster and splits the rest ---
    let response = client
        .post(format!("{base_url}/api/people/t8ap00040/unmerge"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let kept = PersonStore::find_by_id(pool, "t8ap00040", user_id)
        .await?
        .context("unmerged person missing")?;
    assert_eq!(kept.name.as_deref(), Some("Splitter"));
    assert_eq!(kept.face_thumb_id.as_deref(), Some("t8ac00042"));
    assert_eq!(kept.face_cluster_ids, vec!["t8ac00042".to_owned()]);
    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    for cluster in ["t8ac00041", "t8ac00043"] {
        let split = people
            .iter()
            .find(|p| p.id != "t8ap00040" && p.face_cluster_ids == vec![cluster.to_owned()])
            .with_context(|| format!("new person for {cluster} missing"))?;
        assert!(split.name.is_none());
        assert_eq!(split.face_thumb_id.as_deref(), Some(cluster));
    }

    let response = client
        .post(format!("{base_url}/api/people/t8ap00041/unmerge"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let kept = PersonStore::find_by_id(pool, "t8ap00041", user_id)
        .await?
        .context("unmerged null-cover person missing")?;
    assert_eq!(kept.face_cluster_ids, vec!["t8ac00051".to_owned()]);
    assert_eq!(kept.face_thumb_id.as_deref(), Some("t8ac00051"));
    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    let split = people
        .iter()
        .find(|p| p.id != "t8ap00041" && p.face_cluster_ids == vec!["t8ac00052".to_owned()])
        .context("new person for null-cover split missing")?;
    assert!(split.name.is_none());
    assert_eq!(split.face_thumb_id.as_deref(), Some("t8ac00052"));

    let before = PersonStore::list_by_user_id(pool, user_id).await?.len();
    let response = client
        .post(format!("{base_url}/api/people/t8ap00042/unmerge"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let after = PersonStore::list_by_user_id(pool, user_id).await?.len();
    assert_eq!(before, after, "single-cluster unmerge must be a no-op");
    let single = PersonStore::find_by_id(pool, "t8ap00042", user_id)
        .await?
        .context("single-cluster person missing")?;
    assert_eq!(single.face_cluster_ids, vec!["t8ac00061".to_owned()]);
    assert_eq!(single.face_thumb_id.as_deref(), Some("t8ac00061"));

    // --- Thumbnail redirect ---
    let no_redirect = reqwest::Client::builder()
        .redirect(Policy::none())
        .build()?;
    let response = no_redirect
        .get(format!("{base_url}/api/people/t8ap00030/thumbnail"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::TEMPORARY_REDIRECT);
    assert_eq!(
        response
            .headers()
            .get(LOCATION)
            .context("missing location header")?
            .to_str()?,
        "/hosted/face-clusters/t8ac00030.webp"
    );
    assert_eq!(
        response
            .headers()
            .get(CACHE_CONTROL)
            .context("missing cache-control header")?
            .to_str()?,
        "public, max-age=300"
    );

    let response = no_redirect
        .get(format!("{base_url}/api/people/t8ap00043/thumbnail"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::TEMPORARY_REDIRECT);
    assert_eq!(
        response
            .headers()
            .get(LOCATION)
            .context("missing location header")?
            .to_str()?,
        "/hosted/face-clusters/t8ac00081.webp"
    );

    let response = no_redirect
        .get(format!("{base_url}/api/people/t8ap00044/thumbnail"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = no_redirect
        .get(format!("{base_url}/api/people/t8ap99999/thumbnail"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);

    cleanup_phase8a(pool).await?;
    Ok(())
}
