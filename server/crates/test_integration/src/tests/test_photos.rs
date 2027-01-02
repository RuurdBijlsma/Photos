use crate::runner::context::test_context::TestContext;
use crate::test_helpers::{login, media_dir_contents};
use app_state::MakeRelativePath;
use color_eyre::eyre::{ContextCompat, Result, bail};
use common_services::api::album::interfaces::{
    AddMediaToAlbumRequest, CreateAlbumRequest, MediaItemWithAlbums,
};
use common_services::api::theme::interfaces::RandomPhotoResponse;
use common_services::database::album::album::Album;
use material_color_utils::dynamic::variant::Variant;
use reqwest::StatusCode;
use serde_json::Value;
use std::time::{Duration, Instant};
use tokio::fs;
use tokio::time::sleep;
use tracing::info;

pub async fn test_photo_download(context: &TestContext) -> Result<()> {
    // ARRANGE
    login(context).await?;
    let (photos, videos) = media_dir_contents(context)?;
    let client = &context.http_client;
    let url = format!("{}/api/photos/download", context.settings.api.public_url);

    // --- TEST 1: Download a Photo (Happy Path) ---
    if let Some(photo_path) = photos.first() {
        let relative_path = photo_path.make_relative(&context.settings.ingest.media_root)?;

        let response = client
            .get(&url)
            .query(&[("path", &relative_path)])
            .send()
            .await?;

        assert_eq!(response.status(), StatusCode::OK);

        let content_type = response
            .headers()
            .get("content-type")
            .expect("content type header")
            .to_str()?;
        assert!(
            content_type.starts_with("image/"),
            "Expected image mime type, got {content_type}"
        );

        let file_size = fs::metadata(photo_path).await?.len();
        let bytes = response.bytes().await?;
        assert_eq!(
            bytes.len() as u64,
            file_size,
            "Downloaded byte count mismatch for photo"
        );
    } else {
        println!("Skipping photo download test (no photos found in assets)");
    }

    // --- TEST 2: Download a Video (Happy Path) ---
    if let Some(video_path) = videos.first() {
        let relative_path = video_path.make_relative(&context.settings.ingest.media_root)?;

        let response = client
            .get(&url)
            .query(&[("path", &relative_path)])
            .send()
            .await?;

        assert_eq!(response.status(), StatusCode::OK);

        let file_size = fs::metadata(video_path).await?.len();
        let bytes = response.bytes().await?;
        assert_eq!(
            bytes.len() as u64,
            file_size,
            "Downloaded byte count mismatch for video"
        );
    } else {
        println!("Skipping video download test (no videos found in assets)");
    }

    // --- TEST 3: File Not Found ---
    let response = client
        .get(&url)
        .query(&[("path", "non_existent_file.jpg")])
        .send()
        .await?;

    assert_eq!(response.status(), StatusCode::NOT_FOUND);

    // --- TEST 4: Path Traversal Attack (Security) ---
    let media_root = &context.settings.ingest.media_root;
    let parent_dir = media_root.parent().context("Media root has no parent")?;
    let secret_file = parent_dir.join("secret_system_file.txt");
    fs::write(&secret_file, "super secret content").await?;

    let traversal_path = "../secret_system_file.txt";

    let response = client
        .get(&url)
        .query(&[("path", traversal_path)])
        .send()
        .await?;

    let _ = fs::remove_file(secret_file).await;

    assert_eq!(
        response.status(),
        StatusCode::BAD_REQUEST,
        "Traversal attempt should return 400 Bad Request"
    );

    Ok(())
}

pub async fn test_get_full_item(context: &TestContext) -> Result<()> {
    // ARRANGE
    login(context).await?;
    let client = &context.http_client;

    let media_item = sqlx::query!("SELECT id FROM media_item LIMIT 1")
        .fetch_optional(&context.pool)
        .await?;

    if let Some(record) = media_item {
        let valid_id = record.id;
        let valid_id_url = format!(
            "{}/api/photos/{valid_id}/item",
            context.settings.api.public_url
        );

        // --- TEST 1: Valid ID ---
        let response = client.get(&valid_id_url).send().await?;

        assert_eq!(response.status(), StatusCode::OK);
        let item: MediaItemWithAlbums = response.json().await?;
        assert_eq!(item.media_item.id, valid_id);

        // --- TEST 2: Invalid ID ---
        let invalid_id_url = format!(
            "{}/api/photos/invalid-id/item",
            context.settings.api.public_url
        );
        let response = client.get(&invalid_id_url).send().await?;

        assert_eq!(response.status(), StatusCode::NOT_FOUND);
    } else {
        println!("Skipping test_get_full_item (no media items in DB)");
    }

    Ok(())
}

pub async fn test_get_full_item_albums(context: &TestContext) -> Result<()> {
    login(context).await?;
    let client = &context.http_client;
    let base_url = &context.settings.api.public_url;

    let Some(media_record) = sqlx::query!("SELECT id FROM media_item LIMIT 1")
        .fetch_optional(&context.pool)
        .await?
    else {
        println!("Skipping test_get_full_item_albums (no media items in DB)");
        return Ok(());
    };
    let media_id = media_record.id;

    let album: Album = client
        .post(format!("{base_url}/api/album"))
        .json(&CreateAlbumRequest {
            name: "Info Panel Album".to_string(),
            description: None,
            is_public: false,
            media_item_ids: vec![],
        })
        .send()
        .await?
        .json()
        .await?;

    let response = client
        .post(format!("{base_url}/api/album/{}/media", album.id))
        .json(&AddMediaToAlbumRequest {
            media_item_ids: vec![media_id.clone()],
        })
        .send()
        .await?;
    assert_eq!(response.status(), StatusCode::OK);

    let item_url = format!("{base_url}/api/photos/{media_id}/item");
    let response = client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    let item: MediaItemWithAlbums = response.json().await?;
    assert_eq!(item.media_item.id, media_id);
    let fetched_album = item
        .albums
        .iter()
        .find(|a| a.id == album.id)
        .expect("Album not found in media item's albums");
    assert_eq!(fetched_album.name, "Info Panel Album");
    assert_eq!(fetched_album.media_count, 1);

    Ok(())
}

pub async fn test_get_color_theme(context: &TestContext) -> Result<()> {
    // ARRANGE
    login(context).await?;
    let client = &context.http_client;
    let url = format!("{}/api/theme/by-color", context.settings.api.public_url);
    let color = "#FF5733";
    let theme_variant =
        serde_json::to_value(context.settings.ingest.analyzer.theme_generation.variant)?
            .as_str()
            .context("theme variant should serialize to a string")?
            .to_string();

    // ACT
    let response = client
        .get(&url)
        .query(&[
            ("color", color),
            ("variant", theme_variant.as_str()),
            ("contrast", "0.2"),
        ])
        .send()
        .await?;

    // ASSERT
    assert_eq!(response.status(), StatusCode::OK);
    let body: Value = response.json().await?;

    assert!(body.is_object());
    if let Some(obj) = body.as_object() {
        assert!(obj.contains_key("source_color"));
        assert!(obj.contains_key("schemes"));
        let variant = obj
            .get("variant")
            .and_then(|v| v.as_str())
            .expect("key: variant not found");
        let variant_from_json: Variant = serde_json::from_str(&format!("\"{variant}\""))?;
        assert_eq!(
            variant_from_json,
            context.settings.ingest.analyzer.theme_generation.variant
        );
    }

    Ok(())
}

pub async fn test_get_random_photo(context: &TestContext) -> Result<()> {
    let timeout = Duration::from_mins(2);
    let start = Instant::now();
    info!("Waiting for 1 analysis job to complete...");
    loop {
        let ids = sqlx::query_scalar!("SELECT visual_analysis_id FROM color")
            .fetch_all(&context.pool)
            .await?;
        if !ids.is_empty() {
            break;
        }
        if start.elapsed() > timeout {
            bail!("Timed out while waiting for 1 analysis job to complete");
        }
        sleep(Duration::from_secs(2)).await;
    }

    // ARRANGE
    login(context).await?;
    let client = &context.http_client;
    let url = format!("{}/api/theme/random-photo", context.settings.api.public_url);
    let theme_variant =
        serde_json::to_value(context.settings.ingest.analyzer.theme_generation.variant)?
            .as_str()
            .context("theme variant should serialize to a string")?
            .to_string();

    // ACT
    let response = client
        .get(&url)
        .query(&[("variant", theme_variant.as_str()), ("contrast", "0.2")])
        .send()
        .await?;

    // ASSERT
    assert_eq!(response.status(), StatusCode::OK);
    let body: Option<RandomPhotoResponse> = response.json().await?;

    let Some(data) = body else {
        bail!("No random photo data found");
    };
    assert_ne!(data.media_id, "");
    assert_eq!(
        data.theme.variant,
        context.settings.ingest.analyzer.theme_generation.variant
    );

    Ok(())
}

pub async fn test_update_datetime_edits_exif(context: &TestContext) -> Result<()> {
    login(context).await?;
    let client = &context.http_client;

    // Pinned on purpose: this photo's GPS timezone is UTC+2 in June, so the offset assertion holds
    // both now and once media_analyzer lets an explicit offset win over the GPS-derived timezone.
    let media_item = sqlx::query!(
        "SELECT id, relative_path FROM media_item WHERE relative_path = $1",
        "PXL_20250916_155329360.jpg"
    )
    .fetch_optional(&context.pool)
    .await?;

    let Some(item) = media_item else {
        println!("Skipping test_update_datetime_edits_exif (fixture photo not ingested)");
        return Ok(());
    };

    let update_url = format!(
        "{}/api/photos/{}/item",
        context.settings.api.public_url, item.id
    );
    let target_datetime = "2024-06-15T10:30:00";
    let payload = serde_json::json!({
        "takenAtLocal": target_datetime,
        "timezoneOffsetSeconds": 7200
    });

    let response = client.put(&update_url).json(&payload).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    // The DB is rebuilt from the file, so these values only survive if the write reached the tags
    let after = sqlx::query!(
        "SELECT taken_at_local, taken_at_utc, timezone_offset_seconds FROM media_item WHERE id = $1",
        item.id
    )
    .fetch_one(&context.pool)
    .await?;

    assert_eq!(
        after.taken_at_local.format("%Y-%m-%dT%H:%M:%S").to_string(),
        target_datetime
    );
    assert_eq!(after.timezone_offset_seconds, Some(7200));
    assert_eq!(
        after
            .taken_at_utc
            .map(|dt| dt.format("%Y-%m-%dT%H:%M:%SZ").to_string()),
        Some("2024-06-15T08:30:00Z".to_string())
    );

    // Verify EXIF on disk updated
    let file_path = context.settings.ingest.media_root.join(&item.relative_path);
    let et = exiftool::ExifTool::new()?;
    let read_dt: String = et.read_tag(&file_path, "DateTimeOriginal", &[])?;
    assert_eq!(read_dt, "2024:06:15 10:30:00");
    let read_offset: String = et.read_tag(&file_path, "OffsetTimeOriginal", &[])?;
    assert_eq!(read_offset, "+02:00");

    Ok(())
}

pub async fn test_update_video_datetime_edits_exif(context: &TestContext) -> Result<()> {
    login(context).await?;
    let client = &context.http_client;

    let media_item = sqlx::query!(
        "SELECT id, relative_path FROM media_item WHERE relative_path = $1",
        "VID_20190223_155900.mp4"
    )
    .fetch_optional(&context.pool)
    .await?;

    let Some(item) = media_item else {
        println!("Skipping test_update_video_datetime_edits_exif (fixture video not ingested)");
        return Ok(());
    };

    let update_url = format!(
        "{}/api/photos/{}/item",
        context.settings.api.public_url, item.id
    );
    let payload = serde_json::json!({
        "takenAtLocal": "2024-06-15T10:30:00",
        "timezoneOffsetSeconds": 7200
    });

    let response = client.put(&update_url).json(&payload).send().await?;
    assert_eq!(response.status(), StatusCode::OK);

    let after = sqlx::query!(
        "SELECT taken_at_local, taken_at_utc, timezone_offset_seconds FROM media_item WHERE id = $1",
        item.id
    )
    .fetch_one(&context.pool)
    .await?;
    assert_eq!(
        after.taken_at_local.format("%Y-%m-%dT%H:%M:%S").to_string(),
        "2024-06-15T10:30:00"
    );

    let file_path = context.settings.ingest.media_root.join(&item.relative_path);
    let et = exiftool::ExifTool::new()?;
    let read_dt: String = et.read_tag(&file_path, "CreateDate", &[])?;
    assert_eq!(read_dt, "2024:06:15 10:30:00");
    let read_creation_date: String = et.read_tag(&file_path, "CreationDate", &[])?;
    assert_eq!(read_creation_date, "2024:06:15 10:30:00+02:00");

    // The analyzer reads the offset back out of Keys:CreationDate
    assert_eq!(after.timezone_offset_seconds, Some(7200));
    assert_eq!(
        after
            .taken_at_utc
            .map(|dt| dt.format("%Y-%m-%dT%H:%M:%SZ").to_string()),
        Some("2024-06-15T08:30:00Z".to_string())
    );

    Ok(())
}

pub async fn test_update_gps_rejects_before_orientation(context: &TestContext) -> Result<()> {
    login(context).await?;
    let client = &context.http_client;

    let media_item = sqlx::query!(
        "SELECT id, relative_path FROM media_item WHERE relative_path = $1",
        "PXL_20250916_155329360.jpg"
    )
    .fetch_optional(&context.pool)
    .await?;

    let Some(item) = media_item else {
        println!(
            "Skipping test_update_gps_rejects_before_orientation (fixture photo not ingested)"
        );
        return Ok(());
    };

    let file_path = context.settings.ingest.media_root.join(&item.relative_path);
    let before = fs::read(&file_path).await?;
    let update_url = format!(
        "{}/api/photos/{}/item",
        context.settings.api.public_url, item.id
    );
    let payload = serde_json::json!({
        "orientation": 6,
        "gps": { "latitude": 91.0, "longitude": 0.0 }
    });

    let response = client.put(&update_url).json(&payload).send().await?;
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);

    let item_url = format!(
        "{}/api/photos/{}/item",
        context.settings.api.public_url, item.id
    );
    let response = client.get(&item_url).send().await?;
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(
        fs::read(&file_path).await?,
        before,
        "invalid GPS must not rewrite the file"
    );

    Ok(())
}
