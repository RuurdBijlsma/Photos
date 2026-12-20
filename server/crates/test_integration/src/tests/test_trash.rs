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
use common_services::database::user_store::UserStore;
use common_types::dev_constants::PASSWORD;
use common_types::pb::api::OrderedMediaResponse;
use prost::Message;
use reqwest::StatusCode;
use reqwest::cookie::Jar;
use std::sync::Arc;
use tokio::fs;

#[allow(clippy::too_many_lines)]
pub async fn test_soft_deleted_item_access(context: &TestContext) -> Result<()> {
    login(context).await?;
    let base_url = &context.settings.api.public_url;
    let media_id: String = sqlx::query_scalar!(
        "SELECT id FROM media_item WHERE deleted = false ORDER BY created_at LIMIT 1"
    )
    .fetch_one(&context.pool)
    .await?;

    // A second user who can view the item only through a shared album.
    let collaborator_email = "trash-collaborator@example.com";
    let hashed = hash_password(PASSWORD.as_bytes())?;
    let collaborator = UserStore::create(
        &context.pool,
        collaborator_email,
        "Trash Collaborator",
        &hashed,
        common_services::database::app_user::UserRole::User,
        None,
    )
    .await?;

    let album: Album = context
        .http_client
        .post(format!("{base_url}/api/album"))
        .json(&CreateAlbumRequest {
            name: "Trash Shared Album".to_string(),
            description: None,
            is_public: false,
            media_item_ids: vec![media_id.clone()],
        })
        .send()
        .await?
        .json()
        .await?;
    let response = context
        .http_client
        .post(format!("{base_url}/api/album/{}/collaborators", album.id))
        .json(&AddCollaboratorRequest {
            user_id: collaborator.id,
            role: AlbumRole::Viewer,
        })
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let collaborator_jar = Arc::new(Jar::default());
    let collaborator_client = reqwest::Client::builder()
        .cookie_provider(collaborator_jar)
        .build()?;
    let response = collaborator_client
        .post(format!("{base_url}/api/auth/login"))
        .json(&LoginUser {
            email: collaborator_email.to_owned(),
            password: PASSWORD.to_owned(),
        })
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let item_url = format!("{base_url}/api/photos/{media_id}/item");
    let download_url = format!("{base_url}/api/photos/{media_id}/download");
    let reprocess_url = format!("{base_url}/api/photos/{media_id}/reprocess");
    let response = collaborator_client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    // Warm the collaborator view-access cache before soft-deleting.
    let response = collaborator_client.get(&download_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&serde_json::json!({ "ids": [media_id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    // Owners can still inspect and download soft-deleted items; albums are hidden.
    let response = context.http_client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let owner_item: MediaItemWithAlbums = response.json().await?;
    assert!(owner_item.media_item.deleted);
    assert!(owner_item.albums.is_empty());
    let response = context.http_client.get(&download_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    // Binned items cannot be mutated or reprocessed.
    let response = context
        .http_client
        .put(&item_url)
        .json(&serde_json::json!({ "userCaption": "blocked while binned" }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    let response = context.http_client.post(&reprocess_url).send().await?;
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);

    // Collaborators lose both metadata and download access once the item is in Bin.
    let response = collaborator_client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
    let response = collaborator_client.get(&download_url).send().await?;
    assert_eq!(response.status(), StatusCode::NOT_FOUND);

    let response = context
        .http_client
        .post(format!("{base_url}/api/trash/restore"))
        .json(&serde_json::json!({ "ids": [media_id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let response = collaborator_client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    let response = collaborator_client.get(&download_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    Ok(())
}

pub async fn test_trash_timestamps_and_hard_delete(context: &TestContext) -> Result<()> {
    login(context).await?;
    let base_url = &context.settings.api.public_url;
    let item = sqlx::query!(
        r#"
        SELECT
            id,
            relative_path,
            ROUND(EXTRACT(EPOCH FROM sort_timestamp) * 1000)::BIGINT AS "sort_timestamp!",
            ROUND(EXTRACT(EPOCH FROM (taken_at_local - (sort_timestamp AT TIME ZONE 'UTC'))) / 60.0)::INT
                AS "timezone_offset_minutes!"
        FROM media_item
        WHERE deleted = false
        ORDER BY sort_timestamp DESC, id DESC
        LIMIT 1
        "#
    )
    .fetch_one(&context.pool)
    .await?;

    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&serde_json::json!({ "ids": [item.id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let response = context
        .http_client
        .get(format!("{base_url}/api/trash"))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let trash = OrderedMediaResponse::decode(response.bytes().await?)?;
    let trashed = trash
        .items
        .iter()
        .find(|entry| entry.id == item.id)
        .context("soft-deleted item must appear in Bin")?;
    assert_eq!(trashed.sort_timestamp, Some(item.sort_timestamp));
    assert_eq!(
        trashed.timezone_offset_minutes,
        Some(item.timezone_offset_minutes)
    );

    let response = context
        .http_client
        .post(format!("{base_url}/api/trash/restore"))
        .json(&serde_json::json!({ "ids": [item.id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let response = context
        .http_client
        .get(format!("{base_url}/api/trash"))
        .send()
        .await?;
    let trash = OrderedMediaResponse::decode(response.bytes().await?)?;
    ensure!(
        !trash.items.iter().any(|entry| entry.id == item.id),
        "restored item must leave Bin"
    );

    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/soft-delete"))
        .json(&serde_json::json!({ "ids": [item.id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);
    let response = context
        .http_client
        .delete(format!("{base_url}/api/trash/hard-delete"))
        .json(&serde_json::json!({ "ids": [item.id] }))
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let remaining: i64 =
        sqlx::query_scalar!("SELECT COUNT(*) FROM media_item WHERE id = $1", item.id)
            .fetch_one(&context.pool)
            .await?
            .unwrap_or(0);
    assert_eq!(remaining, 0);
    let file_path = context.settings.ingest.media_root.join(&item.relative_path);
    assert!(
        !fs::try_exists(&file_path).await?,
        "hard delete must remove the original file"
    );

    Ok(())
}
