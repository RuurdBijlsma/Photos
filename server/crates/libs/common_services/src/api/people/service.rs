use crate::api::app_error::AppError;
use crate::api::people::interfaces::{MergePersonRequest, UpdatePersonRequest};
use crate::database::person_store::PersonStore;
use common_types::pb::api::{FullPersonMediaResponse, ListPeopleResponse, PersonInfo};
use sqlx::PgPool;
use tracing::instrument;

#[instrument(skip(pool))]
pub async fn get_all_people(pool: &PgPool, user_id: i32) -> Result<ListPeopleResponse, AppError> {
    let people = PersonStore::list_by_user_id(pool, user_id).await?;
    let people_pb = people
        .into_iter()
        .map(|p| PersonInfo {
            id: p.id,
            name: p.name,
            photo_count: p.photo_count,
            face_thumb_id: p.face_thumb_id,
            face_cluster_ids: p.face_cluster_ids,
        })
        .collect();

    Ok(ListPeopleResponse { people: people_pb })
}

#[instrument(skip(pool))]
pub async fn update_person(
    pool: &PgPool,
    person_id: &str,
    user_id: i32,
    payload: &UpdatePersonRequest,
) -> Result<(), AppError> {
    let rows = PersonStore::update(pool, person_id, user_id, payload).await?;
    if rows == 0 {
        return Err(AppError::NotFound(person_id.to_string()));
    }
    Ok(())
}

#[instrument(skip(pool))]
pub async fn merge_person(
    pool: &PgPool,
    person_id: &str,
    user_id: i32,
    payload: &MergePersonRequest,
) -> Result<(), AppError> {
    let existing = PersonStore::find_existing_pair_for_user(
        pool,
        user_id,
        person_id,
        &payload.target_person_id,
    )
    .await?;
    if !existing.iter().any(|id| id == person_id) {
        return Err(AppError::NotFound(person_id.to_string()));
    }
    if person_id == payload.target_person_id {
        return Ok(());
    }
    if !existing.contains(&payload.target_person_id) {
        return Err(AppError::NotFound(payload.target_person_id.clone()));
    }

    PersonStore::merge(pool, person_id, &payload.target_person_id).await?;
    Ok(())
}

#[instrument(skip(pool))]
pub async fn unmerge_person(pool: &PgPool, person_id: &str, user_id: i32) -> Result<(), AppError> {
    let person = PersonStore::find_clusters_by_id(pool, person_id, user_id)
        .await?
        .ok_or_else(|| AppError::NotFound(person_id.to_string()))?;

    PersonStore::unmerge_clusters(
        pool,
        &person.id,
        person.face_thumb_id.as_deref(),
        &person.face_cluster_ids,
        user_id,
    )
    .await?;
    Ok(())
}

#[instrument(skip(pool))]
pub async fn get_person_photos(
    pool: &PgPool,
    person_id: &str,
    user_id: i32,
) -> Result<FullPersonMediaResponse, AppError> {
    let person = PersonStore::find_by_id(pool, person_id, user_id)
        .await?
        .ok_or_else(|| AppError::NotFound(person_id.to_string()))?;

    let items = PersonStore::get_person_media_items(pool, person_id, user_id).await?;

    Ok(FullPersonMediaResponse {
        person: Some(PersonInfo {
            id: person.id,
            name: person.name,
            photo_count: person.photo_count,
            face_thumb_id: person.face_thumb_id,
            face_cluster_ids: person.face_cluster_ids,
        }),
        items,
    })
}
