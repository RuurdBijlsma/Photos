use crate::api::app_error::AppError;
use crate::api::photos::interfaces::{GpsEdit, UpdateMediaItemRequest, UpdateMediaItemResponse};
use crate::database::app_user::UserRole;
use crate::database::cached_store::cached_store;
use crate::database::jobs::JobType;
use crate::database::media_item::media_item::CreateFullMediaItem;
use crate::database::media_item_store::MediaItemStore;
pub use crate::database::media_item_store::ReprocessScope;
use crate::database::{UpdateField, UpdateMediaItemPayload};
use crate::job_queue::enqueue_job;
use crate::utils::{
    nice_id, remove_media_gps, write_exif_orientation, write_media_datetime, write_media_gps,
};
use app_state::{IngestSettings, MakeRelativePath, constants};
use axum::body::Body;
use axum_extra::headers::Range;
use chrono::{FixedOffset, NaiveDateTime};
use color_eyre::Report;
use color_eyre::eyre::eyre;
use exif::{In, Tag, Value};
use fast_image_resize as fr;
use http::{Response, StatusCode, header};
use image::ImageDecoder;
use image::ImageReader;
use sqlx::PgPool;
use std::io::Cursor;
use std::ops::Bound;
use std::path::Path;
use std::process::{Command, Stdio};
use tokio::fs::File;
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio::{fs, task};
use tokio_util::io::ReaderStream;
use tracing::{debug, warn};

const STREAM_BUFFER_BYTES: usize = 64 * 1024;

/// Streams a validated media file to the client
pub async fn download_media_file(
    ingestion: &IngestSettings,
    user_id: i32,
    user_role: UserRole,
    user_media_folder: Option<String>,
    path: &str,
) -> Result<Response<Body>, AppError> {
    // Path Validation
    let file_path = ingestion.media_root.join(path);
    let file_canon = match fs::canonicalize(&file_path).await {
        Ok(path) => path,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            debug!("File not found at path: {}", file_path.display());
            return Err(AppError::NotFound(path.to_owned()));
        }
        Err(e) => {
            return Err(Report::new(e)
                .wrap_err("Failed to canonicalize path")
                .into());
        }
    };

    if !file_canon.starts_with(&ingestion.media_root_canon) {
        warn!("Blocked directory traversal attempt for: {}", path);
        return Err(AppError::BadRequest("Invalid Path".to_owned()));
    }

    // Authorization
    let relative_path = file_canon.make_relative_canon(&ingestion.media_root_canon)?;
    if user_role != UserRole::Admin {
        let Some(user_media_folder) = &user_media_folder else {
            warn!(
                "Access denied for user {}: No media folder assigned.",
                user_id
            );
            return Err(AppError::Forbidden("Denied".to_owned()));
        };
        if !relative_path.starts_with(user_media_folder) {
            warn!(
                "Access denied for user {}: Attempted to access path outside their media folder.",
                user_id
            );
            return Err(AppError::Forbidden("Denied".to_owned()));
        }
    }

    // Get file
    if !ingestion.is_media_file(&file_canon) {
        warn!("Unsupported media type requested: {}", file_canon.display());
        return Err(AppError::UnsupportedMediaType(String::new()));
    }
    let file = match File::open(&file_canon).await {
        Ok(file) => file,
        Err(e) => match e.kind() {
            std::io::ErrorKind::NotFound => Err(AppError::NotFound(path.to_owned())),
            std::io::ErrorKind::PermissionDenied => Err(AppError::Forbidden("Denied".to_owned())),
            _ => Err(Report::new(e).wrap_err("Failed to open media file").into()),
        }?,
    };

    let metadata = file
        .metadata()
        .await
        .map_err(|e| Report::new(e).wrap_err("Failed to read file metadata"))?;
    let file_size = metadata.len();

    // Streaming Response
    let stream = ReaderStream::with_capacity(file, STREAM_BUFFER_BYTES);
    let body = Body::from_stream(stream);
    let mime_type = mime_guess::from_path(&file_canon).first_or_octet_stream();
    let filename = Path::new(path)
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("mediafile");
    let disposition = format!("inline; filename=\"{filename}\"");
    let disposition_header = header::HeaderValue::from_str(&disposition)
        .unwrap_or(header::HeaderValue::from_static("inline"));

    Ok(Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, mime_type.as_ref())
        .header(header::CONTENT_DISPOSITION, disposition_header)
        .header(header::CONTENT_LENGTH, file_size)
        .header(
            header::CACHE_CONTROL,
            "private, max-age=31536000, immutable",
        )
        .body(body)
        .map_err(|e| Report::new(e).wrap_err("Failed to build response"))?)
}

pub async fn thumbnail_on_demand_cached(
    pool: &PgPool,
    size: i32,
    media_item_id: &str,
    ingest_settings: &IngestSettings,
) -> Result<Vec<u8>, AppError> {
    let cache_dir = &ingest_settings.on_demand_thumbs_cache_root;
    let cache_filename = format!("{media_item_id}_{size}.jpg");
    let cache_path = cache_dir.join(&cache_filename);

    if let Ok(cached_data) = fs::read(&cache_path).await {
        return Ok(cached_data);
    }

    let item = cached_store()
        .get_rel_path_and_user_id_for_media_item(pool, media_item_id)
        .await?;
    let media_path = ingest_settings.media_root.join(&item.relative_path);
    let is_video = ingest_settings.is_video_file(&media_path);

    let image_bytes = task::spawn_blocking(move || {
        if is_video {
            video_thumb_on_demand(&media_path, size)
        } else {
            image_thumb_on_demand(&media_path, size)
        }
    })
    .await
    .map_err(|e| AppError::Internal(eyre!("Task join error: {e}")))??;

    if let Err(e) = fs::write(&cache_path, &image_bytes).await {
        tracing::log::warn!("Failed to write thumbnail to cache: {e}");
    }

    Ok(image_bytes)
}

fn video_thumb_on_demand(path: &Path, target_size: i32) -> Result<Vec<u8>, AppError> {
    let seek_time = "0.5";

    let output = Command::new("ffmpeg")
        .args([
            "-ss",
            seek_time, // Fast seek (before -i)
            "-i",
            path.to_str()
                .ok_or(AppError::BadRequest("Invalid Path".to_owned()))?,
            "-vf",
            &format!("scale={target_size}:-2"), // Resize during decode
            "-frames:v",
            "1", // Extract exactly one frame
            "-f",
            "image2", // Force image output format
            "-c:v",
            "mjpeg", // Use JPEG encoder
            "-q:v",
            "4", // Quality scale (1-31, lower is better)
            "-update",
            "1",
            "pipe:1", // Output to stdout
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .output()
        .map_err(|e| {
            AppError::Internal(eyre!(e).wrap_err("Failed to execute ffmpeg for video thumbnail"))
        })?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        // If 0.5s failed (video might be very short), try again at 0s
        if stderr.contains("Output file is empty") && seek_time != "0" {
            return video_thumb_on_demand_at_zero(path, target_size);
        }
        return Err(AppError::Internal(eyre!("ffmpeg failed: {}", stderr)));
    }

    Ok(output.stdout)
}

fn video_thumb_on_demand_at_zero(path: &Path, target_size: i32) -> Result<Vec<u8>, AppError> {
    let output = Command::new("ffmpeg")
        .args([
            "-i",
            path.to_str()
                .ok_or(AppError::BadRequest("Invalid Path".to_owned()))?,
            "-vf",
            &format!("scale={target_size}:-2"),
            "-frames:v",
            "1",
            "-f",
            "image2",
            "-c:v",
            "mjpeg",
            "-q:v",
            "4",
            "pipe:1",
        ])
        .output()
        .map_err(|e| AppError::Internal(eyre!(e)))?;

    Ok(output.stdout)
}

fn image_thumb_on_demand(path: &Path, target_size: i32) -> Result<Vec<u8>, AppError> {
    let file_bytes = std::fs::read(path)
        .map_err(|e| AppError::Internal(eyre!(e).wrap_err("Failed to read image source")))?;

    let is_jpeg = path
        .extension()
        .and_then(|ext| ext.to_str())
        .is_some_and(|s| s.eq_ignore_ascii_case("jpg") || s.eq_ignore_ascii_case("jpeg"));
    if is_jpeg && let Some(thumb_bytes) = try_extract_exif_thumbnail(&file_bytes, target_size) {
        return Ok(thumb_bytes);
    }

    let thumb_bytes = quick_image_resize(path, &file_bytes, target_size)?;
    Ok(thumb_bytes)
}

fn try_extract_exif_thumbnail(file_bytes: &[u8], target_size: i32) -> Option<Vec<u8>> {
    let mut cursor = Cursor::new(file_bytes);
    let exif_reader = exif::Reader::new();
    let Ok(exif_data) = exif_reader.read_from_container(&mut cursor) else {
        return None;
    };

    let offset_field = exif_data.get_field(Tag::JPEGInterchangeFormat, In(1));
    let length_field = exif_data.get_field(Tag::JPEGInterchangeFormatLength, In(1));
    let (Some(off_f), Some(len_f)) = (offset_field, length_field) else {
        return None;
    };

    let off_val = match off_f.value {
        Value::Long(ref v) if !v.is_empty() => Some(v[0]),
        Value::Short(ref v) if !v.is_empty() => Some(u32::from(v[0])),
        _ => None,
    }?;

    let len_val = match len_f.value {
        Value::Long(ref v) if !v.is_empty() => Some(v[0]),
        Value::Short(ref v) if !v.is_empty() => Some(u32::from(v[0])),
        _ => None,
    }?;
    let start = off_val as usize;
    let end = start + len_val as usize;
    if end > file_bytes.len() {
        return None;
    }

    let thumb_bytes = &exif_data.buf()[start..end];
    let min_height = (target_size as f32 * 0.9) as usize;
    if let Ok(dim) = imagesize::blob_size(thumb_bytes)
        && (dim.height >= min_height)
    {
        return Some(thumb_bytes.to_vec());
    }

    None
}

fn quick_image_resize(path: &Path, file_bytes: &[u8], size: i32) -> Result<Vec<u8>, AppError> {
    let mut img = image::load_from_memory(file_bytes)
        .map_err(|e| AppError::Internal(eyre!(e).wrap_err("Failed to decode image for resize")))?;

    let mut decoder = ImageReader::open(path)
        .map_err(|e| AppError::Internal(eyre!("Failed to open image for orientation: {}", e)))?
        .into_decoder()
        .map_err(|e| AppError::Internal(eyre!("Failed to init decoder: {}", e)))?;

    if let Ok(orientation) = decoder.orientation() {
        img.apply_orientation(orientation);
    }

    let (width, height) = (img.width(), img.height());
    let aspect_ratio = width as f32 / height as f32;
    let (dst_width, dst_height) = if width > height {
        (size as u32, (size as f32 / aspect_ratio) as u32)
    } else {
        ((size as f32 * aspect_ratio) as u32, size as u32)
    };

    let src_image = fr::images::Image::from_vec_u8(
        width,
        height,
        img.to_rgb8().into_raw(),
        fr::PixelType::U8x3,
    )
    .map_err(|e| AppError::Internal(eyre!("Resize source creation error: {e}")))?;

    let mut dst_image = fr::images::Image::new(dst_width, dst_height, fr::PixelType::U8x3);
    let mut resizer = fr::Resizer::new();
    resizer
        .resize(&src_image, &mut dst_image, None)
        .map_err(|e| AppError::Internal(eyre!("Resizing failed: {e}")))?;

    let mut buffer = Vec::new();
    let mut cursor = Cursor::new(&mut buffer);
    let mut encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut cursor, 80);

    encoder
        .encode(
            dst_image.buffer(),
            dst_width,
            dst_height,
            image::ExtendedColorType::Rgb8,
        )
        .map_err(|e| AppError::Internal(eyre!(e).wrap_err("Failed to encode JPEG")))?;

    Ok(buffer)
}

pub async fn stream_video_file(
    pool: &PgPool,
    ingest_settings: &IngestSettings,
    user_id: i32,
    user_role: UserRole,
    media_item_id: &str,
    range_header: Option<Range>,
) -> Result<Response<Body>, AppError> {
    let item = cached_store()
        .get_rel_path_and_user_id_for_media_item(pool, media_item_id)
        .await?;

    // Confirm ownership, admin privilege, or album access for shared items
    if item.user_id != user_id
        && user_role != UserRole::Admin
        && !crate::api::album::service::can_view_media_item(pool, user_id, media_item_id).await?
    {
        return Err(AppError::Forbidden("Denied".to_owned()));
    }

    let media_path = ingest_settings.media_root.join(&item.relative_path);
    let mut file = File::open(&media_path)
        .await
        .map_err(|_| AppError::Internal(eyre!("Failed to open video file")))?;
    let metadata = file
        .metadata()
        .await
        .map_err(|e| eyre!("Can't get file metadata {e}"))?;
    let file_size = metadata.len();
    if file_size == 0 {
        return Err(AppError::RangeNotSatisfiable {
            message: "The video file is empty.".to_string(),
            file_size,
        });
    }

    let mut start = 0;
    let mut end = file_size - 1;
    let mut is_partial = false;

    if let Some(range) = range_header
        && let Some((start_bound, end_bound)) = range.satisfiable_ranges(file_size).next()
    {
        is_partial = true;

        start = match start_bound {
            Bound::Included(n) => n,
            Bound::Excluded(n) => n + 1,
            Bound::Unbounded => 0,
        };

        end = match end_bound {
            Bound::Included(n) => n,
            Bound::Excluded(n) => n - 1,
            Bound::Unbounded => file_size - 1,
        };
    }

    // Safety check for bounds
    if start > end || start >= file_size {
        return Err(AppError::RangeNotSatisfiable {
            message: "The requested byte range is unsatisfiable.".to_string(),
            file_size,
        });
    }

    let content_length = end - start + 1;

    file.seek(std::io::SeekFrom::Start(start))
        .await
        .map_err(|e| eyre!("Can't seek in video file {e}"))?;

    // streaming chunks
    let reader = file.take(content_length);
    let stream = ReaderStream::with_capacity(reader, STREAM_BUFFER_BYTES);
    let body = Body::from_stream(stream);

    let mime_type = mime_guess::from_path(&media_path).first_or_octet_stream();

    let mut response = Response::builder()
        .header(header::CONTENT_TYPE, mime_type.as_ref())
        .header(header::ACCEPT_RANGES, "bytes")
        .header(
            header::CACHE_CONTROL,
            "private, max-age=31536000, immutable",
        );

    if is_partial {
        response = response.status(StatusCode::PARTIAL_CONTENT).header(
            header::CONTENT_RANGE,
            format!("bytes {start}-{end}/{file_size}"),
        );
    } else {
        response = response.status(StatusCode::OK);
    }

    Ok(response
        .header(header::CONTENT_LENGTH, content_length)
        .body(body)
        .map_err(|e| eyre!("Can't create video stream response {e}"))?)
}

pub async fn reprocess_media_item(
    pool: &PgPool,
    settings: &IngestSettings,
    media_item_id: &str,
    user_id: i32,
    relative_path: &str,
    scope: ReprocessScope,
) -> Result<(), AppError> {
    let file_path = settings.media_root.join(relative_path);
    if !file_path.exists() {
        return Err(AppError::NotFound(
            "No file found for media item".to_owned(),
        ));
    }

    // check if item is owned by user
    let item = cached_store()
        .get_rel_path_and_user_id_for_media_item(pool, media_item_id)
        .await?;
    if item.user_id != user_id {
        return Err(AppError::Forbidden("Denied".to_owned()));
    }

    let analyzer = media_analyzer::MediaAnalyzer::builder()
        .build()
        .await
        .map_err(|e| AppError::Internal(eyre!("Failed to build MediaAnalyzer: {}", e)))?;

    let media_info = analyzer
        .analyze_media(&file_path)
        .await
        .map_err(|e| AppError::Internal(eyre!("Failed to analyze media {:?}: {}", file_path, e)))?;

    let create_item: CreateFullMediaItem = media_info.into();

    let mut tx = pool.begin().await?;

    // Update main item and metadata child tables with the specified scope
    MediaItemStore::update_full(&mut tx, media_item_id, &create_item, scope).await?;

    tx.commit().await?;

    // Only enqueue pipeline worker jobs if this was a Full reprocess
    if scope == ReprocessScope::Full {
        enqueue_job::<()>(pool, settings, JobType::IngestThumbnails)
            .relative_path(relative_path)
            .user_id(user_id)
            .call()
            .await?;
        enqueue_job::<()>(pool, settings, JobType::IngestAnalysis)
            .relative_path(relative_path)
            .user_id(user_id)
            .call()
            .await?;
    }

    Ok(())
}

async fn apply_orientation_update(
    pool: &PgPool,
    settings: &IngestSettings,
    media_item_id: &str,
    user_id: i32,
    new_orientation: i32,
) -> Result<String, AppError> {
    let relative_path = MediaItemStore::find_relative_path_by_id(pool, media_item_id)
        .await?
        .ok_or_else(|| AppError::NotFound(media_item_id.to_owned()))?;

    let file_path = settings.media_root.join(&relative_path);
    if !file_path.exists() {
        return Err(AppError::BadRequest(
            "Cannot modify orientation because the media file is missing from disk.".to_string(),
        ));
    }

    write_exif_orientation(&file_path, new_orientation)?;

    reprocess_media_item(
        pool,
        settings,
        media_item_id,
        user_id,
        &relative_path,
        ReprocessScope::Full,
    )
    .await?;

    let thumb_dir = settings.thumbnails_root.join(media_item_id);
    if thumb_dir.exists() {
        let _ = tokio::fs::remove_dir_all(&thumb_dir).await;
    }

    let new_id = nice_id(constants().database.media_item_id_length);
    let mut tx = pool.begin().await?;
    MediaItemStore::change_media_item_id(&mut tx, media_item_id, &new_id).await?;
    tx.commit().await?;

    cached_store().invalidate_media_item(media_item_id).await;
    cached_store().invalidate_all_album_view_access();

    Ok(new_id)
}

fn validate_gps(gps: &UpdateField<GpsEdit>) -> Result<(), AppError> {
    if let UpdateField::Value(gps_edit) = gps
        && (!(-90.0..=90.0).contains(&gps_edit.latitude)
            || !(-180.0..=180.0).contains(&gps_edit.longitude))
    {
        return Err(AppError::BadRequest(format!(
            "Invalid coordinates: {}, {}",
            gps_edit.latitude, gps_edit.longitude
        )));
    }
    Ok(())
}

async fn apply_gps_write(
    file_path: &Path,
    gps: &UpdateField<GpsEdit>,
    is_video: bool,
) -> Result<(), AppError> {
    let coordinates = match gps {
        UpdateField::Value(gps_edit) => Some((gps_edit.latitude, gps_edit.longitude)),
        UpdateField::SetNull => None,
        UpdateField::Ignore => return Ok(()),
    };
    let target_file_path = file_path.to_path_buf();
    task::spawn_blocking(move || match coordinates {
        Some((latitude, longitude)) => {
            write_media_gps(&target_file_path, latitude, longitude, is_video)
        }
        None => remove_media_gps(&target_file_path, is_video),
    })
    .await
    .map_err(|e| AppError::Internal(eyre!("Failed to spawn blocking task: {e}")))?
    .map_err(|e| AppError::Internal(eyre!("Failed to write GPS tags: {e}")))?;
    Ok(())
}

async fn apply_datetime_write(
    pool: &PgPool,
    media_item_id: &str,
    file_path: &Path,
    taken_at_local: Option<NaiveDateTime>,
    timezone_offset_seconds: &UpdateField<i32>,
) -> Result<(), AppError> {
    let current = sqlx::query!(
        "SELECT taken_at_local, is_video FROM media_item WHERE id = $1",
        media_item_id
    )
    .fetch_one(pool)
    .await?;

    let formatted_dt = taken_at_local
        .unwrap_or(current.taken_at_local)
        .format("%Y:%m:%d %H:%M:%S")
        .to_string();

    let target_file_path = file_path.to_path_buf();
    let is_video = current.is_video;
    let timezone_offset_seconds = timezone_offset_seconds.clone();
    task::spawn_blocking(move || {
        write_media_datetime(
            &target_file_path,
            &formatted_dt,
            &timezone_offset_seconds,
            is_video,
        )
    })
    .await
    .map_err(|e| AppError::Internal(eyre!("Failed to spawn blocking task: {e}")))?
    .map_err(|e| AppError::Internal(eyre!("Failed to write datetime tags: {e}")))?;

    Ok(())
}

// The three update stages (orientation, GPS/datetime, caption) are one linear flow; splitting would only add plumbing
#[allow(clippy::too_many_lines)]
pub async fn update_media_item(
    pool: &PgPool,
    settings: &IngestSettings,
    media_item_id: &str,
    user_id: i32,
    payload: &UpdateMediaItemRequest,
) -> Result<UpdateMediaItemResponse, AppError> {
    let mut current_id = media_item_id.to_owned();

    let existing_item = MediaItemStore::find_by_id(pool, media_item_id)
        .await?
        .ok_or_else(|| AppError::NotFound(media_item_id.to_owned()))?;

    if existing_item.user_id != user_id {
        return Err(if existing_item.deleted {
            AppError::NotFound(media_item_id.to_owned())
        } else {
            AppError::Forbidden("Denied".to_owned())
        });
    }

    if existing_item.deleted {
        return Err(AppError::BadRequest(
            "Cannot modify a media item in the bin.".to_owned(),
        ));
    }

    let UpdateMediaItemRequest {
        taken_at_local,
        user_caption,
        use_panorama_viewer,
        timezone_offset_seconds,
        orientation,
        gps,
    } = payload;

    // Validate timezone offset if provided
    if let UpdateField::Value(v) = timezone_offset_seconds
        && FixedOffset::east_opt(*v).is_none()
    {
        return Err(AppError::BadRequest(format!(
            "Invalid timezone offset: {}",
            *v
        )));
    }

    // Parse the datetime up front: nothing below may modify the file or the item for a bad value
    let taken_at_local = taken_at_local
        .as_deref()
        .map(|dt| NaiveDateTime::parse_from_str(dt, "%Y-%m-%dT%H:%M:%S"))
        .transpose()
        .map_err(|e| AppError::BadRequest(format!("Invalid date format: {e}")))?;
    validate_gps(gps)?;

    // 1. Process EXIF Orientation update if provided
    if let Some(new_orientation) = orientation {
        current_id =
            apply_orientation_update(pool, settings, &current_id, user_id, *new_orientation)
                .await?;
    }

    // 2. Process GPS and/or Datetime updates (writes directly to file EXIF)
    let is_editing_gps = gps.not_ignore();
    let is_editing_datetime =
        taken_at_local.is_some() || !matches!(timezone_offset_seconds, UpdateField::Ignore);

    if is_editing_gps || is_editing_datetime {
        let relative_path = MediaItemStore::find_relative_path_by_id(pool, &current_id)
            .await?
            .ok_or_else(|| AppError::NotFound(current_id.clone()))?;

        let file_path = settings.media_root.join(&relative_path);
        if !file_path.exists() {
            return Err(AppError::BadRequest(
                "Cannot modify media item because the media file is missing from disk.".to_string(),
            ));
        }

        if is_editing_gps {
            apply_gps_write(&file_path, gps, existing_item.is_video).await?;
        }

        if is_editing_datetime {
            apply_datetime_write(
                pool,
                &current_id,
                &file_path,
                taken_at_local,
                timezone_offset_seconds,
            )
            .await?;
        }

        // Re-analyze metadata once without wiping thumbnails or running visual neural analysis
        reprocess_media_item(
            pool,
            settings,
            &current_id,
            user_id,
            &relative_path,
            ReprocessScope::MetadataOnly,
        )
        .await?;
    }

    // 3. Process caption / panorama updates if provided
    let has_other_updates =
        !matches!(user_caption, UpdateField::Ignore) || use_panorama_viewer.is_some();

    if has_other_updates {
        let mut tx = pool.begin().await?;

        MediaItemStore::update(
            &mut *tx,
            &current_id,
            UpdateMediaItemPayload {
                user_caption: user_caption.clone(),
                taken_at_local: None,
                taken_at_utc: UpdateField::Ignore,
                sort_timestamp: None,
                timezone_offset_seconds: UpdateField::Ignore,
                use_panorama_viewer: *use_panorama_viewer,
            },
        )
        .await?;

        tx.commit().await?;
    }

    Ok(UpdateMediaItemResponse {
        media_item_id: current_id,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validate_gps_accepts_ignore_set_null_and_bounds() {
        for gps in [
            UpdateField::Ignore,
            UpdateField::SetNull,
            UpdateField::Value(GpsEdit {
                latitude: 90.0,
                longitude: 180.0,
            }),
            UpdateField::Value(GpsEdit {
                latitude: -90.0,
                longitude: -180.0,
            }),
        ] {
            assert!(validate_gps(&gps).is_ok());
        }
    }

    #[test]
    fn validate_gps_rejects_out_of_range_and_non_finite() {
        for (latitude, longitude) in [
            (90.1, 0.0),
            (0.0, 180.1),
            (f64::NAN, 0.0),
            (0.0, f64::INFINITY),
        ] {
            let result = validate_gps(&UpdateField::Value(GpsEdit {
                latitude,
                longitude,
            }));
            assert!(
                matches!(result, Err(AppError::BadRequest(_))),
                "{latitude}, {longitude}"
            );
        }
    }
}
