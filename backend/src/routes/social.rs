use actix_web::{web, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::merchant_json;
use crate::state::AppState;

#[derive(Deserialize)]
pub struct FollowRequest {
    pub following_id: Option<String>,
    #[serde(alias = "followingId")]
    pub following_id_camel: Option<String>,
}

pub async fn follow(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<FollowRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let following_id = body
        .following_id
        .as_deref()
        .or(body.following_id_camel.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    if following_id.is_empty() || following_id == auth.id {
        return Err(bad_request("invalid_following"));
    }
    let exists: bool = sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM merchants WHERE id = $1)")
        .bind(&following_id)
        .fetch_one(&state.db)
        .await?;
    if !exists {
        return Err(not_found("user_not_found"));
    }
    let inserted = sqlx::query(
        "INSERT INTO followers (id, follower_id, following_id) VALUES ($1,$2,$3) \
         ON CONFLICT (follower_id, following_id) DO NOTHING",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(&auth.id)
    .bind(&following_id)
    .execute(&state.db)
    .await?;
    if inserted.rows_affected() > 0 {
        let follower_name: String =
            sqlx::query_scalar("SELECT name FROM merchants WHERE id = $1")
                .bind(&auth.id)
                .fetch_optional(&state.db)
                .await?
                .unwrap_or_default();
        let _ = sqlx::query(
            "INSERT INTO notifications (id, user_id, title, body, type) VALUES ($1,$2,$3,$4,'follow')",
        )
        .bind(Uuid::new_v4().to_string())
        .bind(&following_id)
        .bind("New follower")
        .bind(format!("{follower_name} started following you"))
        .execute(&state.db)
        .await;
        let push_state = state.get_ref().clone();
        let push_target = following_id.clone();
        let push_body = format!("{follower_name} started following you");
        let push_data = json!({
            "type": "follow",
            "title": follower_name,
            "body": push_body,
            "actor_id": auth.id,
            "actor_name": follower_name,
            "follower_id": auth.id,
        });
        tokio::spawn(async move {
            crate::push::send_to_user(
                &push_state,
                &push_target,
                "New follower",
                &push_body,
                push_data,
            )
            .await;
        });
    }
    Ok(HttpResponse::Ok().json(json!({"following": true})))
}

pub async fn unfollow(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let following_id = path.into_inner();
    sqlx::query(
        "DELETE FROM followers WHERE follower_id = $1 AND following_id = $2",
    )
    .bind(&auth.id)
    .bind(&following_id)
    .execute(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({"following": false})))
}

#[derive(Deserialize)]
pub struct OffsetParams {
    pub limit: Option<i64>,
    pub offset: Option<i64>,
    pub page: Option<i64>,
}

pub async fn following(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<OffsetParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(100).clamp(1, 200);
    let offset = params.offset.unwrap_or(0).clamp(0, 2000);
    let total: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM followers WHERE follower_id = $1")
        .bind(&auth.id)
        .fetch_one(&state.db)
        .await?;
    let ids: Vec<String> = sqlx::query_scalar(
        "SELECT following_id FROM followers WHERE follower_id = $1 \
         ORDER BY created_at DESC LIMIT $2 OFFSET $3",
    )
    .bind(&auth.id)
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let has_more = offset + (ids.len() as i64) < total;
    Ok(HttpResponse::Ok().json(json!({
        "following": ids,
        "count": total,
        "hasMore": has_more,
    })))
}

pub async fn notifications(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<OffsetParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(100).clamp(1, 100);
    let offset = params.offset.unwrap_or(0).clamp(0, 2000);
    let total: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM notifications WHERE user_id = $1")
        .bind(&auth.id)
        .fetch_one(&state.db)
        .await?;
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(n) FROM (SELECT * FROM notifications WHERE user_id = $1 \
         ORDER BY created_at DESC LIMIT $2 OFFSET $3) n",
    )
    .bind(&auth.id)
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let has_more = offset + (rows.len() as i64) < total;
    Ok(HttpResponse::Ok().json(json!({
        "notifications": rows,
        "count": total,
        "hasMore": has_more,
    })))
}

pub async fn notification_read(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    sqlx::query("UPDATE notifications SET is_read = TRUE WHERE id = $1 AND user_id = $2")
        .bind(&path.into_inner())
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn notifications_read_all(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    sqlx::query("UPDATE notifications SET is_read = TRUE WHERE user_id = $1 AND NOT is_read")
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn notification_delete(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    sqlx::query("DELETE FROM notifications WHERE id = $1 AND user_id = $2")
        .bind(&path.into_inner())
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn reel_comments(
    state: web::Data<AppState>,
    path: web::Path<String>,
    params: web::Query<OffsetParams>,
) -> ApiResult<HttpResponse> {
    let reel_id = path.into_inner();
    let limit = params.limit.unwrap_or(200).clamp(1, 200);
    let offset = params.offset.unwrap_or(0).clamp(0, 2000);
    let total: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM comments WHERE reel_id = $1 AND moderation_status = 'approved'",
    )
    .bind(&reel_id)
    .fetch_one(&state.db)
    .await?;
    let mut rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(c) FROM (SELECT * FROM comments \
         WHERE reel_id = $1 AND moderation_status = 'approved' \
         ORDER BY timestamp ASC LIMIT $2 OFFSET $3) c",
    )
    .bind(&reel_id)
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    for row in rows.iter_mut() {
        if let Some(obj) = row.as_object_mut() {
            if let Some(t) = obj.get("comment_text").cloned() {
                obj.insert("text".to_string(), t);
            }
        }
    }
    let has_more = offset + (rows.len() as i64) < total;
    Ok(HttpResponse::Ok().json(json!({
        "comments": rows,
        "count": total,
        "hasMore": has_more,
    })))
}

#[derive(Deserialize)]
pub struct CommentRequest {
    pub id: Option<String>,
    pub text: Option<String>,
    pub comment: Option<String>,
    pub image_url: Option<String>,
    #[serde(alias = "imageUrl")]
    pub image_url_camel: Option<String>,
}

pub async fn add_comment(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: web::Json<CommentRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let reel_id = path.into_inner();
    let text = body
        .text
        .as_deref()
        .or(body.comment.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    let image_url = body
        .image_url
        .as_deref()
        .or(body.image_url_camel.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    if text.is_empty() && image_url.is_empty() {
        return Err(bad_request("invalid_comment"));
    }
    if text.chars().count() > 2000 {
        return Err(bad_request("comment_too_long"));
    }
    let reel_exists: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM reels WHERE id = $1 AND NOT is_deleted AND is_visible AND moderation_status = 'approved')",
    )
        .bind(&reel_id)
        .fetch_one(&state.db)
        .await?;
    if !reel_exists {
        return Err(not_found("reel_not_found"));
    }
    let user = crate::models::load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| not_found("user_not_found"))?;
    let merchant_name = user.get("name").and_then(Value::as_str).unwrap_or_default().to_string();
    let merchant_avatar = user.get("avatar_uri").and_then(Value::as_str).unwrap_or_default().to_string();
    let id = match body.id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(client_id)
            if client_id.len() <= 128
                && client_id
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_') =>
        {
            let existing: Option<(String, String)> = sqlx::query_as(
                "SELECT merchant_id, reel_id FROM comments WHERE id = $1",
            )
            .bind(client_id)
            .fetch_optional(&state.db)
            .await?;
            if let Some((owner, existing_reel)) = existing {
                if owner == auth.id && existing_reel == reel_id {
                    let mut row: Value = sqlx::query_scalar(
                        "SELECT row_to_json(c) FROM (SELECT * FROM comments WHERE id = $1) c",
                    )
                    .bind(client_id)
                    .fetch_one(&state.db)
                    .await?;
                    if let Some(obj) = row.as_object_mut() {
                        if let Some(t) = obj.get("comment_text").cloned() {
                            obj.insert("text".to_string(), t);
                        }
                    }
                    return Ok(HttpResponse::Ok().json(row));
                }
                return Err(ApiError::Conflict("comment_id_conflict".to_string()));
            }
            client_id.to_string()
        }
        _ => Uuid::new_v4().to_string(),
    };
    sqlx::query(
        "INSERT INTO comments (id, reel_id, merchant_id, merchant_name, merchant_avatar, comment_text, image_url, moderation_status) \
         VALUES ($1,$2,$3,$4,$5,$6,$7,'approved')",
    )
    .bind(&id)
    .bind(&reel_id)
    .bind(&auth.id)
    .bind(&merchant_name)
    .bind(&merchant_avatar)
    .bind(&text)
    .bind(&image_url)
    .execute(&state.db)
    .await?;
    let reel_owner: Option<String> =
        sqlx::query_scalar("SELECT merchant_id FROM reels WHERE id = $1")
            .bind(&reel_id)
            .fetch_optional(&state.db)
            .await
            .ok()
            .flatten();
    if let Some(owner_id) = reel_owner.filter(|o| o != &auth.id) {
        let preview: String = if !text.is_empty() {
            text.chars().take(100).collect()
        } else {
            "📷 Comment".to_string()
        };
        let _ = sqlx::query(
            "INSERT INTO notifications (id, user_id, title, body, type) VALUES ($1,$2,$3,$4,'comment')",
        )
        .bind(Uuid::new_v4().to_string())
        .bind(&owner_id)
        .bind(&merchant_name)
        .bind(&preview)
        .execute(&state.db)
        .await;
        let push_state = state.get_ref().clone();
        let push_data = json!({
            "type": "comment",
            "title": "New comment",
            "body": preview,
            "reel_id": reel_id,
            "actor_id": auth.id,
            "actor_name": merchant_name,
            "actor_avatar": merchant_avatar,
        });
        tokio::spawn(async move {
            crate::push::send_to_user(&push_state, &owner_id, "New comment", &preview, push_data)
                .await;
        });
    }
    let mut row: Value = sqlx::query_scalar(
        "SELECT row_to_json(c) FROM (SELECT * FROM comments WHERE id = $1) c",
    )
    .bind(&id)
    .fetch_one(&state.db)
    .await?;
    if let Some(obj) = row.as_object_mut() {
        if let Some(t) = obj.get("comment_text").cloned() {
            obj.insert("text".to_string(), t);
        }
    }
    Ok(HttpResponse::Ok().json(row))
}

pub async fn delete_comment(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<(String, String)>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let (reel_id, comment_id) = path.into_inner();
    let author: Option<String> =
        sqlx::query_scalar("SELECT merchant_id FROM comments WHERE id = $1 AND reel_id = $2")
            .bind(&comment_id)
            .bind(&reel_id)
            .fetch_optional(&state.db)
            .await?;
    let Some(author) = author else {
        return Err(not_found("comment_not_found"));
    };
    if author != auth.id {
        let reel_owner: Option<String> =
            sqlx::query_scalar("SELECT merchant_id FROM reels WHERE id = $1")
                .bind(&reel_id)
                .fetch_optional(&state.db)
                .await?;
        if reel_owner.as_deref() != Some(auth.id.as_str()) {
            crate::auth::require_admin(&state, &auth.id).await?;
        }
    }
    sqlx::query("DELETE FROM comments WHERE id = $1")
        .bind(&comment_id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn toggle_reel_like(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: Option<web::Json<Value>>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let reel_id = path.into_inner();
    let mut tx = state.db.begin().await?;
    let exists: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM reels WHERE id = $1 AND NOT is_deleted AND is_visible AND moderation_status = 'approved')",
    )
        .bind(&reel_id)
        .fetch_one(&mut *tx)
        .await?;
    if !exists {
        return Err(not_found("reel_not_found"));
    }
    let currently_liked: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM reel_likes WHERE reel_id = $1 AND user_id = $2)",
    )
    .bind(&reel_id)
    .bind(&auth.id)
    .fetch_one(&mut *tx)
    .await?;
    let desired = body
        .as_ref()
        .and_then(|b| b.get("liked"))
        .and_then(Value::as_bool);
    let target = desired.unwrap_or(!currently_liked);
    let mut pending_like_push: Option<(String, String, Value)> = None;
    let liked = if target {
        let inserted = sqlx::query(
            "INSERT INTO reel_likes (id, reel_id, user_id) VALUES ($1,$2,$3) \
             ON CONFLICT (reel_id, user_id) DO NOTHING",
        )
        .bind(Uuid::new_v4().to_string())
        .bind(&reel_id)
        .bind(&auth.id)
        .execute(&mut *tx)
        .await?;
        if inserted.rows_affected() > 0 {
            let reel_owner: Option<String> =
                sqlx::query_scalar("SELECT merchant_id FROM reels WHERE id = $1")
                    .bind(&reel_id)
                    .fetch_optional(&mut *tx)
                    .await
                    .ok()
                    .flatten();
            if let Some(owner_id) = reel_owner.filter(|o| o != &auth.id) {
                let actor: Option<(String, String)> =
                    sqlx::query_as("SELECT name, avatar_uri FROM merchants WHERE id = $1")
                        .bind(&auth.id)
                        .fetch_optional(&mut *tx)
                        .await
                        .ok()
                        .flatten();
                let (actor_name, actor_avatar) =
                    actor.unwrap_or_else(|| ("Someone".to_string(), String::new()));
                let body = format!("{actor_name} liked your reel");
                let _ = sqlx::query(
                    "INSERT INTO notifications (id, user_id, title, body, type) VALUES ($1,$2,$3,$4,'like')",
                )
                .bind(Uuid::new_v4().to_string())
                .bind(&owner_id)
                .bind("New like")
                .bind(&body)
                .execute(&mut *tx)
                .await;
                let push_data = json!({
                    "type": "like",
                    "title": "New like",
                    "body": body,
                    "reel_id": reel_id,
                    "actor_id": auth.id,
                    "actor_name": actor_name,
                    "actor_avatar": actor_avatar,
                });
                pending_like_push = Some((owner_id, body, push_data));
            }
        }
        true
    } else {
        sqlx::query("DELETE FROM reel_likes WHERE reel_id = $1 AND user_id = $2")
            .bind(&reel_id)
            .bind(&auth.id)
            .execute(&mut *tx)
            .await?;
        false
    };
    let likes_count: i64 = sqlx::query_scalar("SELECT likes_count::bigint FROM reels WHERE id = $1")
        .bind(&reel_id)
        .fetch_one(&mut *tx)
        .await?;
    tx.commit().await?;
    if let Some((owner_id, body, push_data)) = pending_like_push {
        let push_state = state.get_ref().clone();
        tokio::spawn(async move {
            crate::push::send_to_user(&push_state, &owner_id, "New like", &body, push_data).await;
        });
    }
    Ok(HttpResponse::Ok().json(json!({"liked": liked, "likes_count": likes_count})))
}

pub async fn list_merchants(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<OffsetParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let page = params.page.unwrap_or(1).clamp(1, 200);
    let limit = params.limit.unwrap_or(50).clamp(1, 100);
    let offset = (page - 1) * limit;
    let total: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM merchants WHERE account_type = 'professional' AND NOT is_banned",
    )
    .fetch_one(&state.db)
    .await?;
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(m) FROM (SELECT * FROM merchants \
         WHERE account_type = 'professional' AND NOT is_banned \
         ORDER BY created_at DESC LIMIT $1 OFFSET $2) m",
    )
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let users: Vec<Value> = rows
        .iter()
        .map(|row| {
            let mut u = merchant_json(row);
            if let Some(obj) = u.as_object_mut() {
                obj.remove("email");
                obj.remove("phone");
                obj.remove("store_payment_info");
            }
            u
        })
        .collect();
    Ok(HttpResponse::Ok().json(json!({
        "users": users,
        "count": total,
        "page": page,
        "limit": limit,
    })))
}

pub async fn get_user(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let user_id = path.into_inner();
    let row: Option<serde_json::Value> = sqlx::query_scalar(
        "SELECT row_to_json(m) FROM (SELECT * FROM merchants WHERE id = $1 AND NOT is_banned) m",
    )
    .bind(&user_id)
    .fetch_optional(&state.db)
    .await?;
    let Some(row) = row else {
        return Err(not_found("user_not_found"));
    };
    let mut user = merchant_json(&row);
    if let Some(obj) = user.as_object_mut() {
        obj.remove("email");
        obj.remove("phone");
        obj.remove("store_payment_info");
    }
    Ok(HttpResponse::Ok().json(user))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/users/follow", web::post().to(follow))
        .route("/api/v1/users/follow/{id}", web::delete().to(unfollow))
        .route("/api/v1/users/following", web::get().to(following))
        .route("/api/v1/users", web::get().to(list_merchants))
        .route("/api/v1/users/{id}", web::get().to(get_user))
        .route("/api/v1/notifications", web::get().to(notifications))
        .route("/api/v1/notifications/read-all", web::post().to(notifications_read_all))
        .route("/api/v1/notifications/{id}/read", web::post().to(notification_read))
        .route("/api/v1/notifications/{id}", web::delete().to(notification_delete))
        .route("/api/v1/reels/{id}/comments", web::get().to(reel_comments))
        .route("/api/v1/reels/{id}/comments", web::post().to(add_comment))
        .route("/api/v1/reels/{reelId}/comments/{commentId}", web::delete().to(delete_comment))
        .route("/api/v1/reels/{id}/like", web::post().to(toggle_reel_like));
}
