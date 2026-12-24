use actix_multipart::Multipart;
use actix_web::{web, HttpResponse};
use futures_util::StreamExt;
use serde::Deserialize;
use serde_json::json;
use tokio::io::AsyncWriteExt as _;
use uuid::Uuid;

use crate::auth::{check_rate_limit, require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::state::AppState;

const MAX_UPLOAD_BYTES: usize = 16 * 1024 * 1024;
const ALLOWED_TYPES: [&str; 6] = ["product", "reel", "avatar", "comment", "chat", "private"];

fn mime_for_path(path: &str) -> &'static str {
    let lower = path.to_lowercase();
    if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
        "image/jpeg"
    } else if lower.ends_with(".png") {
        "image/png"
    } else if lower.ends_with(".webp") {
        "image/webp"
    } else if lower.ends_with(".gif") {
        "image/gif"
    } else if lower.ends_with(".mp4") {
        "video/mp4"
    } else if lower.ends_with(".mov") {
        "video/quicktime"
    } else if lower.ends_with(".mp3") {
        "audio/mpeg"
    } else if lower.ends_with(".pdf") {
        "application/pdf"
    } else {
        "application/octet-stream"
    }
}

const ALLOWED_EXTENSIONS: [&str; 12] = [
    ".jpg", ".jpeg", ".png", ".webp", ".gif", ".mp4", ".mov", ".webm", ".mp3", ".m4a", ".wav", ".pdf",
];

fn sanitized_extension(filename: &str) -> Option<String> {
    let ext = filename.rsplit('.').next()?.to_lowercase();
    let ext: String = ext
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .take(8)
        .collect();
    if ext.is_empty() {
        return None;
    }
    let dotted = format!(".{ext}");
    if ALLOWED_EXTENSIONS.contains(&dotted.as_str()) {
        Some(dotted)
    } else {
        None
    }
}

fn is_allowed_mime(mime: &str) -> bool {
    let m = mime.to_lowercase();
    m.starts_with("image/jpeg")
        || m.starts_with("image/png")
        || m.starts_with("image/webp")
        || m.starts_with("image/gif")
        || m.starts_with("video/mp4")
        || m.starts_with("video/quicktime")
        || m.starts_with("video/webm")
        || m.starts_with("audio/")
        || m.starts_with("application/pdf")
        || m == "application/octet-stream"
}

#[derive(Deserialize)]
pub struct UploadParams {
    #[serde(alias = "type")]
    pub upload_type: Option<String>,
}

pub async fn upload(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<UploadParams>,
    mut payload: Multipart,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    check_rate_limit(&state, "upload", &auth.id, 300, 3600).await?;

    let upload_type = params
        .upload_type
        .as_deref()
        .unwrap_or("product")
        .trim()
        .to_lowercase();
    if !ALLOWED_TYPES.contains(&upload_type.as_str()) {
        return Err(bad_request("invalid_upload_type"));
    }
    let is_private = upload_type == "chat" || upload_type == "private";
    let subdir = if is_private { "private".to_string() } else { upload_type.clone() };

    let quota_mb = state.cfg.upload_daily_quota_mb;
    let quota_key = format!(
        "rl:upload:{}:{}",
        auth.id,
        chrono::Utc::now().format("%Y%m%d")
    );
    if quota_mb > 0 {
        if let Some(mut conn) = state.redis.clone() {
            use redis::AsyncCommands;
            let already_used: i64 = conn.get(&quota_key).await.unwrap_or(0);
            if already_used >= quota_mb * 1024 * 1024 {
                return Err(ApiError::RateLimited("too_many_uploads".to_string()));
            }
        }
    }

    while let Some(field) = payload.next().await {
        let mut field = field.map_err(|_| bad_request("invalid_multipart"))?;
        let content_disposition = field.content_disposition().clone();
        let Some(original_name) = content_disposition
            .and_then(|cd| cd.get_filename().map(str::to_string))
        else {
            continue;
        };
        let content_type = field
            .content_type()
            .map(|m| m.to_string())
            .unwrap_or_else(|| mime_for_path(&original_name).to_string());
        let Some(ext) = sanitized_extension(&original_name) else {
            return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
        };
        if !is_allowed_mime(&content_type) {
            return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
        }
        if ext == ".pdf" && !is_private {
            return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
        }

        let stored_name = format!("{}{}", Uuid::new_v4().simple(), ext);
        let dir = std::path::Path::new(&state.cfg.upload_dir).join(&subdir);
        tokio::fs::create_dir_all(&dir).await.map_err(|err| ApiError::Internal(err.into()))?;
        let path = dir.join(&stored_name);
        let mut file = tokio::fs::File::create(&path)
            .await
            .map_err(|err| ApiError::Internal(err.into()))?;

        let mut total: usize = 0;
        let mut too_large = false;
        while let Some(chunk) = field.next().await {
            let chunk = chunk.map_err(|_| bad_request("invalid_multipart"))?;
            total += chunk.len();
            if total > MAX_UPLOAD_BYTES {
                too_large = true;
                break;
            }
            file.write_all(&chunk)
                .await
                .map_err(|err| ApiError::Internal(err.into()))?;
        }
        let _ = file.flush().await;
        if too_large {
            let _ = tokio::fs::remove_file(&path).await;
            return Ok(HttpResponse::PayloadTooLarge().json(json!({
                "error": "file_too_large",
                "max_bytes": MAX_UPLOAD_BYTES,
            })));
        }

        if quota_mb > 0 {
            if let Some(mut conn) = state.redis.clone() {
                use redis::AsyncCommands;
                let used: i64 = conn.incr(&quota_key, total as i64).await.unwrap_or(0);
                if used == total as i64 {
                    let _ = conn.expire::<_, ()>(&quota_key, 86_400).await;
                }
                if used > quota_mb * 1024 * 1024 {
                    let _ = tokio::fs::remove_file(&path).await;
                    return Err(ApiError::RateLimited("too_many_uploads".to_string()));
                }
            }
        }

        let url = if is_private {
            format!("{}/api/v1/media/private/{stored_name}", state.cfg.public_base_url)
        } else {
            format!("{}/{subdir}/{stored_name}", state.cfg.public_base_url)
        };
        return Ok(HttpResponse::Ok().json(json!({
            "cdn_url": url,
            "url": url,
            "file_name": stored_name,
            "byte_size": total,
            "file_size": total,
            "mime_type": content_type,
            "is_private": is_private,
        })));
    }

    Err(bad_request("missing_file"))
}

pub async fn presign(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let _ = &state;
    Err(ApiError::NotImplemented("direct_upload_not_available".to_string()))
}

pub async fn complete(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let _ = &state;
    Err(ApiError::NotImplemented("direct_upload_not_available".to_string()))
}

pub async fn private_file(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<actix_files::NamedFile> {
    require_active(&state, &auth.id).await?;
    let filename = path.into_inner();
    if filename.contains('/') || filename.contains('\\') || filename.contains("..") {
        return Err(not_found("file_not_found"));
    }
    let participant: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM messages m \
         JOIN conversations c ON c.id = m.conversation_id \
         WHERE (m.media_url LIKE '%' || $1 OR m.thumbnail_url LIKE '%' || $1) \
           AND (c.user1_id = $2 OR c.user2_id = $2))",
    )
    .bind(&filename)
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    if !participant {
        return Err(not_found("file_not_found"));
    }
    let disk_path = std::path::Path::new(&state.cfg.upload_dir)
        .join("private")
        .join(&filename);
    actix_files::NamedFile::open(disk_path).map_err(|_| not_found("file_not_found"))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/media/upload", web::post().to(upload))
        .route("/api/v1/media/presign", web::post().to(presign))
        .route("/api/v1/media/complete", web::post().to(complete))
        .route("/api/v1/media/private/{filename}", web::get().to(private_file));
}
