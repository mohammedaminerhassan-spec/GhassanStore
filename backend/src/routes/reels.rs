use actix_web::{web, HttpRequest, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{require_active, require_professional, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{decode_cursor_ms_id, encode_cursor_ms_id};
use crate::routes::optional_user_id;
use crate::state::AppState;

const REEL_COLUMNS: &str = "r.id, r.product_id, r.video_uri, r.thumbnail_uri, \
    r.moderation_frame_urls, r.audio_uri, r.description, r.title, r.category, r.language, \
    r.media_type, r.mime_type, r.file_size, r.duration_seconds, r.width, r.height, \
    r.views_count, r.likes_count, r.comments_count, r.merchant_id, r.merchant_name, \
    r.merchant_avatar, r.is_visible, r.moderation_status, r.date_added, r.created_at";

#[derive(Deserialize)]
pub struct ListParams {
    pub limit: Option<i64>,
    pub cursor: Option<String>,
    pub merchant_id: Option<String>,
    #[serde(alias = "merchantId")]
    pub merchant_id_camel: Option<String>,
    pub user_id: Option<String>,
    #[serde(alias = "userId")]
    pub user_id_camel: Option<String>,
}

async fn load_reel(state: &AppState, id: &str) -> ApiResult<Value> {
    sqlx::query_scalar::<_, Value>(&format!(
        "SELECT row_to_json(r) FROM (SELECT {REEL_COLUMNS} FROM reels r WHERE r.id = $1 AND NOT r.is_deleted) r"
    ))
    .bind(id)
    .fetch_optional(&state.db)
    .await?
    .ok_or_else(|| not_found("reel_not_found"))
}

pub async fn list(
    state: web::Data<AppState>,
    req: HttpRequest,
    params: web::Query<ListParams>,
) -> ApiResult<HttpResponse> {
    let limit = params.limit.unwrap_or(20).clamp(1, 40);
    let viewer = optional_user_id(&req, &state);
    let merchant_id = params
        .merchant_id
        .as_deref()
        .or(params.merchant_id_camel.as_deref())
        .or(params.user_id.as_deref())
        .or(params.user_id_camel.as_deref())
        .filter(|v| !v.is_empty())
        .map(str::to_string);
    let cursor = params.cursor.as_deref().and_then(decode_cursor_ms_id);
    let is_own_view = merchant_id.is_some()
        && viewer.is_some()
        && merchant_id.as_deref() == viewer.as_deref();
    let visibility = if is_own_view {
        "TRUE"
    } else {
        "(r.is_visible AND r.moderation_status = 'approved')"
    };

    let rows: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(r) FROM (SELECT {REEL_COLUMNS} FROM reels r \
         WHERE NOT r.is_deleted AND {visibility} \
         AND ($1::text IS NULL OR r.merchant_id = $1) \
         AND ($2::bigint IS NULL OR (r.date_added, r.id) < ($2, $3)) \
         ORDER BY r.date_added DESC, r.id DESC LIMIT $4) r"
    ))
    .bind(&merchant_id)
    .bind(cursor.as_ref().map(|c| c.0))
    .bind(cursor.as_ref().map(|c| c.1.clone()))
    .bind(limit + 1)
    .fetch_all(&state.db)
    .await?;

    let has_more = rows.len() as i64 > limit;
    let mut items = rows;
    if has_more {
        items.truncate(limit as usize);
    }
    let next_cursor = if has_more {
        items.last().and_then(|item| {
            let ms = item.get("date_added").and_then(Value::as_i64)?;
            let id = item.get("id")?.as_str()?;
            Some(encode_cursor_ms_id(ms, id))
        })
    } else {
        None
    };

    let mut response = HttpResponse::Ok();
    if is_own_view {
        response.insert_header(("Cache-Control", "private, no-store"));
    } else {
        response.insert_header(("Cache-Control", "public, max-age=15, stale-while-revalidate=60"));
    }
    response.insert_header(("X-Has-More", has_more.to_string()));
    if let Some(cursor) = &next_cursor {
        response.insert_header(("X-Next-Cursor", cursor.clone()));
    }
    Ok(response.json(items))
}

#[derive(Deserialize)]
pub struct ReelBody {
    pub id: Option<String>,
    pub product_id: Option<String>,
    #[serde(alias = "productId")]
    pub product_id_camel: Option<String>,
    pub video_uri: Option<String>,
    #[serde(alias = "videoUri")]
    pub video_uri_camel: Option<String>,
    pub thumbnail_uri: Option<String>,
    #[serde(alias = "thumbnailUri")]
    pub thumbnail_uri_camel: Option<String>,
    pub audio_uri: Option<String>,
    #[serde(alias = "audioUri")]
    pub audio_uri_camel: Option<String>,
    pub description: Option<String>,
    pub title: Option<String>,
    pub category: Option<String>,
    pub language: Option<String>,
    pub media_type: Option<String>,
    #[serde(alias = "mediaType")]
    pub media_type_camel: Option<String>,
    pub mime_type: Option<String>,
    #[serde(alias = "mimeType")]
    pub mime_type_camel: Option<String>,
    pub file_size: Option<i64>,
    #[serde(alias = "fileSize")]
    pub file_size_camel: Option<i64>,
    pub duration_seconds: Option<i64>,
    #[serde(alias = "durationSeconds")]
    pub duration_seconds_camel: Option<i64>,
    pub width: Option<i64>,
    pub height: Option<i64>,
    pub moderation_frame_urls: Option<Vec<String>>,
    #[serde(alias = "moderationFrameUrls")]
    pub moderation_frame_urls_camel: Option<Vec<String>>,
}

fn pick<'a>(a: Option<&'a String>, b: Option<&'a String>) -> Option<&'a String> {
    a.or(b)
}

pub async fn create(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<ReelBody>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let video_uri = pick(body.video_uri.as_ref(), body.video_uri_camel.as_ref())
        .map(|s| s.trim())
        .unwrap_or_default();
    if video_uri.is_empty() {
        return Err(bad_request("invalid_reel"));
    }
    let merchant_name: String =
        sqlx::query_scalar("SELECT name FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_one(&state.db)
            .await?;
    let merchant_avatar: String =
        sqlx::query_scalar("SELECT avatar_uri FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_one(&state.db)
            .await?;
    let id = match body.id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(client_id) => {
            if client_id.len() > 128
                || !client_id
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
            {
                return Err(bad_request("invalid_id"));
            }
            let exists: bool =
                sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM reels WHERE id = $1)")
                    .bind(client_id)
                    .fetch_one(&state.db)
                    .await?;
            if exists {
                return Err(ApiError::Conflict("reel_id_conflict".to_string()));
            }
            client_id.to_string()
        }
        None => Uuid::new_v4().to_string(),
    };
    let product_id = pick(body.product_id.as_ref(), body.product_id_camel.as_ref())
        .filter(|s| !s.is_empty())
        .cloned();
    let moderation_frames = body
        .moderation_frame_urls
        .clone()
        .or_else(|| body.moderation_frame_urls_camel.clone())
        .unwrap_or_default();
    let moderation_frames_json =
        serde_json::to_string(&moderation_frames).unwrap_or_else(|_| "[]".to_string());
    sqlx::query(
        "INSERT INTO reels (id, product_id, video_uri, thumbnail_uri, audio_uri, description, \
         title, category, language, media_type, mime_type, file_size, duration_seconds, width, \
         height, merchant_id, merchant_name, merchant_avatar, moderation_status, moderation_frame_urls, is_visible) \
         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,'approved',$19,TRUE)",
    )
    .bind(&id)
    .bind(product_id)
    .bind(video_uri)
    .bind(pick(body.thumbnail_uri.as_ref(), body.thumbnail_uri_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.audio_uri.as_ref(), body.audio_uri_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(body.description.as_deref().unwrap_or_default())
    .bind(body.title.as_deref().unwrap_or_default())
    .bind(body.category.as_deref().unwrap_or_default())
    .bind(body.language.as_deref().unwrap_or_default())
    .bind(pick(body.media_type.as_ref(), body.media_type_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.mime_type.as_ref(), body.mime_type_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(body.file_size.or(body.file_size_camel).unwrap_or(0))
    .bind(body.duration_seconds.or(body.duration_seconds_camel).unwrap_or(0))
    .bind(body.width.unwrap_or(0))
    .bind(body.height.unwrap_or(0))
    .bind(&auth.id)
    .bind(&merchant_name)
    .bind(&merchant_avatar)
    .bind(&moderation_frames_json)
    .execute(&state.db)
    .await?;
    let reel = load_reel(&state, &id).await?;
    Ok(HttpResponse::Ok().json(reel))
}

pub async fn detail(
    state: web::Data<AppState>,
    req: HttpRequest,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    let reel = load_reel(&state, &path).await?;
    let viewer = optional_user_id(&req, &state);
    let owner = reel.get("merchant_id").and_then(Value::as_str);
    let is_owner = viewer.is_some() && owner == viewer.as_deref();
    let approved = reel.get("moderation_status").and_then(Value::as_str) == Some("approved");
    let visible = reel.get("is_visible").and_then(Value::as_bool).unwrap_or(true);
    if (!approved || !visible) && !is_owner {
        return Err(not_found("reel_not_found"));
    }
    Ok(HttpResponse::Ok().json(reel))
}

pub async fn update(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: web::Json<ReelBody>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let id = path.into_inner();
    let existing = load_reel(&state, &id).await?;
    if existing.get("merchant_id").and_then(Value::as_str) != Some(auth.id.as_str()) {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    let mut builder = sqlx::QueryBuilder::new("UPDATE reels SET ");
    let mut first = true;
    macro_rules! set_str {
        ($builder:expr, $first:expr, $col:literal, $val:expr) => {
            if let Some(v) = $val {
                if !$first {
                    $builder.push(", ");
                }
                $first = false;
                $builder.push(concat!($col, " = "));
                $builder.push_bind(v.clone());
            }
        };
    }
    macro_rules! set_num {
        ($builder:expr, $first:expr, $col:literal, $val:expr) => {
            if let Some(v) = $val {
                if !$first {
                    $builder.push(", ");
                }
                $first = false;
                $builder.push(concat!($col, " = "));
                $builder.push_bind(v);
            }
        };
    }
    set_str!(builder, first, "video_uri", pick(body.video_uri.as_ref(), body.video_uri_camel.as_ref()));
    set_str!(builder, first, "thumbnail_uri", pick(body.thumbnail_uri.as_ref(), body.thumbnail_uri_camel.as_ref()));
    set_str!(builder, first, "audio_uri", pick(body.audio_uri.as_ref(), body.audio_uri_camel.as_ref()));
    set_str!(builder, first, "description", body.description.as_ref());
    set_str!(builder, first, "title", body.title.as_ref());
    set_str!(builder, first, "category", body.category.as_ref());
    set_str!(builder, first, "language", body.language.as_ref());
    set_str!(builder, first, "media_type", pick(body.media_type.as_ref(), body.media_type_camel.as_ref()));
    set_str!(builder, first, "mime_type", pick(body.mime_type.as_ref(), body.mime_type_camel.as_ref()));
    set_num!(builder, first, "file_size", body.file_size.or(body.file_size_camel));
    set_num!(builder, first, "duration_seconds", body.duration_seconds.or(body.duration_seconds_camel));
    set_num!(builder, first, "width", body.width);
    set_num!(builder, first, "height", body.height);
    if let Some(product_id) = pick(body.product_id.as_ref(), body.product_id_camel.as_ref()) {
        if !first { builder.push(", "); }
        first = false;
        builder.push("product_id = ");
        builder.push_bind(product_id.clone());
    }
    if !first {
        builder.push(" WHERE id = ");
        builder.push_bind(&id);
        builder.build().execute(&state.db).await?;
    }
    let reel = load_reel(&state, &id).await?;
    Ok(HttpResponse::Ok().json(reel))
}

pub async fn delete(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let id = path.into_inner();
    let existing = load_reel(&state, &id).await?;
    if existing.get("merchant_id").and_then(Value::as_str) != Some(auth.id.as_str()) {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    sqlx::query("UPDATE reels SET is_deleted = TRUE WHERE id = $1")
        .bind(&id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

static VIEW_DEDUP: std::sync::OnceLock<
    std::sync::Mutex<
        std::collections::HashMap<(String, String), std::time::Instant>,
    >,
> = std::sync::OnceLock::new();

fn memory_dedup_view(user_id: &str, reel_id: &str) -> bool {
    let cache = VIEW_DEDUP.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()));
    let now = std::time::Instant::now();
    let mut map = cache.lock().unwrap_or_else(|e| e.into_inner());
    if map.len() > 10_000 {
        map.retain(|_, t| now.duration_since(*t) < std::time::Duration::from_secs(600));
        if map.len() > 10_000 {
            map.clear();
        }
    }
    map.insert((user_id.to_string(), reel_id.to_string()), now).is_none()
}

pub async fn record_view(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let id = path.into_inner();
    let reel = load_reel(&state, &id).await?;
    let is_visible = reel.get("is_visible").and_then(Value::as_bool).unwrap_or(false);
    let is_approved = reel.get("moderation_status").and_then(Value::as_str) == Some("approved");
    if !is_visible || !is_approved {
        return Err(not_found("reel_not_found"));
    }
    let mut counted = true;
    let mut redis_ok = false;
    if let Some(mut conn) = state.redis.clone() {
        let acquired: Result<Option<String>, redis::RedisError> = redis::cmd("SET")
            .arg(format!("view:{}:{}", auth.id, id))
            .arg("1")
            .arg("NX")
            .arg("EX")
            .arg(86_400)
            .query_async(&mut conn)
            .await;
        if let Ok(value) = acquired {
            redis_ok = true;
            counted = value.is_some();
        }
    }
    if !redis_ok {
        counted = memory_dedup_view(&auth.id, &id);
    }
    if counted {
        sqlx::query("UPDATE reels SET views_count = views_count + 1 WHERE id = $1")
            .bind(&id)
            .execute(&state.db)
            .await?;
    }
    let views_count: i64 =
        sqlx::query_scalar("SELECT views_count::bigint FROM reels WHERE id = $1")
            .bind(&id)
            .fetch_one(&state.db)
            .await?;
    Ok(HttpResponse::Ok().json(json!({
        "ok": true,
        "counted": counted,
        "deduped": !counted,
        "queued": false,
        "durable": true,
        "views_count": views_count,
    })))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/reels", web::get().to(list))
        .route("/api/v1/reels", web::post().to(create))
        .route("/api/v1/reels/{id}", web::get().to(detail))
        .route("/api/v1/reels/{id}", web::put().to(update))
        .route("/api/v1/reels/{id}", web::patch().to(update))
        .route("/api/v1/reels/{id}", web::delete().to(delete))
        .route("/api/v1/reels/{id}/view", web::post().to(record_view));
}
