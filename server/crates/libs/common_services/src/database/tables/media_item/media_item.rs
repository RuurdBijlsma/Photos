use crate::api::album::interfaces::MediaItemPersonRef;
use crate::database::media_item::camera_settings::CameraSettings;
use crate::database::media_item::gps::Gps;
use crate::database::media_item::media_features::{CreateMediaFeatures, ReadMediaFeatures};
use crate::database::media_item::time_details::TimeDetails;
use crate::database::media_item::weather::Weather;
use crate::database::visual_analysis::visual_analysis::ReadVisualAnalysis;
use chrono::{DateTime, NaiveDateTime, Utc};
use media_analyzer::MediaMetadata;
use serde::{Deserialize, Serialize};
use sqlx::types::Json;

#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct MediaItemIdAndHash {
    pub media_item_id: String,
    pub hash: String,
}

/// The root struct representing a '`media_item`' and all its available, nested information.
#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct CreateFullMediaItem {
    pub hash: String,
    pub width: i32,
    pub height: i32,
    pub is_video: bool,
    pub duration_ms: Option<i64>,
    pub taken_at_local: NaiveDateTime,
    pub taken_at_utc: Option<DateTime<Utc>>,
    pub timezone_name: Option<String>,
    pub timezone_offset_seconds: Option<i32>,
    pub use_panorama_viewer: bool,
    pub gps: Option<Gps>,
    pub time: TimeDetails,
    pub weather: Option<Weather>,
    pub media_features: CreateMediaFeatures,
    pub camera_settings: CameraSettings,
    pub orientation: i32,
}

impl From<MediaMetadata> for CreateFullMediaItem {
    fn from(result: MediaMetadata) -> Self {
        let media_features = CreateMediaFeatures {
            mime_type: result.basic.mime_type,
            size_bytes: result.basic.size_bytes as i64,
            is_motion_photo: result.features.is_motion_photo,
            motion_photo_presentation_timestamp: result
                .features
                .motion_photo_presentation_timestamp,
            is_hdr: result.features.is_hdr,
            is_burst: result.features.is_burst,
            burst_id: result.features.burst_id,
            capture_fps: result.features.capture_fps.map(|fps| fps as f32),
            video_fps: result.features.video_fps.map(|fps| fps as f32),
            is_nightsight: result.features.is_night_sight,
            is_timelapse: result.features.is_timelapse,
            exif: result.exif,
            audio_sample_rate: result.features.audio_sample_rate,
            audio_format: result.features.audio_format,
            audio_channels: result.features.audio_channels,
            compressor_id: result.features.compressor_id,
        };

        Self {
            hash: result.hash,
            width: result.basic.width as i32,
            height: result.basic.height as i32,
            is_video: result.features.is_video,
            duration_ms: result.basic.duration.map(|d_sec| (d_sec * 1000.0) as i64),
            taken_at_local: result.time.datetime_local,
            taken_at_utc: result.time.datetime_utc,
            timezone_name: result.time.clone().timezone.map(|t| t.name),
            timezone_offset_seconds: result.time.clone().timezone.map(|t| t.offset_seconds),
            use_panorama_viewer: result.use_panorama_viewer,
            gps: result.gps.map(Into::into),
            time: result.time.into(),
            weather: result.weather.map(Into::into),
            media_features,
            camera_settings: result.camera.into(),
            orientation: result.basic.orientation.unwrap_or(1) as i32,
        }
    }
}

/// The root struct representing a '`media_item`' and all its available, nested information.
#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct FullMediaItem {
    pub id: String,
    pub user_id: i32,
    pub hash: String,
    pub filename: String,
    pub relative_path: String,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
    pub missing_since: Option<DateTime<Utc>>,
    pub width: i32,
    pub height: i32,
    pub orientation: i32,
    pub is_video: bool,
    pub duration_ms: Option<i64>,
    pub taken_at_local: NaiveDateTime,
    pub taken_at_utc: Option<DateTime<Utc>>,
    pub timezone_name: Option<String>,
    pub timezone_offset_seconds: Option<i32>,
    pub use_panorama_viewer: bool,
    pub has_thumbnails: bool,
    pub deleted: bool,
    pub visual_analyses: Vec<ReadVisualAnalysis>,
    pub gps: Option<Gps>,
    pub time: TimeDetails,
    pub weather: Option<Weather>,
    pub media_features: ReadMediaFeatures,
    pub camera_settings: CameraSettings,
    pub user_caption: Option<String>,
    pub panorama_config: Option<serde_json::Value>,
}

#[derive(Debug, Clone)]
pub struct FullMediaItemRow {
    pub id: String,
    pub user_id: i32,
    pub hash: String,
    pub filename: String,
    pub relative_path: String,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
    pub missing_since: Option<DateTime<Utc>>,
    pub width: i32,
    pub height: i32,
    pub orientation: i32,
    pub is_video: bool,
    pub duration_ms: Option<i64>,
    pub taken_at_local: NaiveDateTime,
    pub taken_at_utc: Option<DateTime<Utc>>,
    pub timezone_name: Option<String>,
    pub timezone_offset_seconds: Option<i32>,
    pub use_panorama_viewer: bool,
    pub has_thumbnails: bool,
    pub deleted: bool,
    pub visual_analyses: Json<Vec<ReadVisualAnalysis>>,
    pub people: Json<Vec<MediaItemPersonRef>>,
    pub gps: Option<Json<Gps>>,
    pub time: Json<TimeDetails>,
    pub weather: Option<Json<Weather>>,
    pub media_features: Json<ReadMediaFeatures>,
    pub camera_settings: Json<CameraSettings>,
    pub user_caption: Option<String>,
    pub panorama_config: Option<Json<serde_json::Value>>,
}

impl FullMediaItemRow {
    #[must_use]
    pub fn into_item_and_people(self) -> (FullMediaItem, Vec<MediaItemPersonRef>) {
        let item = FullMediaItem {
            id: self.id,
            user_id: self.user_id,
            hash: self.hash,
            filename: self.filename,
            relative_path: self.relative_path,
            created_at: self.created_at,
            updated_at: self.updated_at,
            missing_since: self.missing_since,
            width: self.width,
            height: self.height,
            orientation: self.orientation,
            is_video: self.is_video,
            duration_ms: self.duration_ms,
            taken_at_local: self.taken_at_local,
            taken_at_utc: self.taken_at_utc,
            timezone_name: self.timezone_name,
            timezone_offset_seconds: self.timezone_offset_seconds,
            use_panorama_viewer: self.use_panorama_viewer,
            has_thumbnails: self.has_thumbnails,
            deleted: self.deleted,
            visual_analyses: self.visual_analyses.0,
            gps: self.gps.map(|g| g.0),
            time: self.time.0,
            weather: self.weather.map(|w| w.0),
            media_features: self.media_features.0,
            camera_settings: self.camera_settings.0,
            user_caption: self.user_caption,
            panorama_config: self.panorama_config.map(|p| p.0),
        };
        (item, self.people.0)
    }
}

impl From<FullMediaItemRow> for FullMediaItem {
    fn from(r: FullMediaItemRow) -> Self {
        r.into_item_and_people().0
    }
}
