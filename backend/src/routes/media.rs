use actix_web::{web, HttpResponse};
use chrono::Utc;
use hmac::{Hmac, Mac};
use serde::Deserialize;
use serde_json::json;
use sha2::{Digest, Sha256};
use uuid::Uuid;

use crate::auth::{check_rate_limit, require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::state::AppState;

type HmacSha256 = Hmac<Sha256>;

const ALLOWED_TYPES: [&str; 6] = ["product", "reel", "avatar", "comment", "chat", "private"];
const IMAGE_CAP_BYTES: i64 = 16 * 1024 * 1024;
const CHAT_CAP_BYTES: i64 = 16 * 1024 * 1024;

fn storage_configured(state: &AppState) -> bool {
    !state.cfg.storage_endpoint.is_empty()
        && !state.cfg.storage_bucket.is_empty()
        && state.cfg.storage_access_key_id.is_some()
        && state.cfg.storage_secret_access_key.is_some()
}

fn is_private_kind(kind: &str) -> bool {
    kind == "chat" || kind == "private"
}

fn cap_for_kind(state: &AppState, kind: &str) -> i64 {
    if kind == "reel" {
        // Env-configured global cap (default 64MB).
        if state.cfg.storage_max_bytes > 0 {
            state.cfg.storage_max_bytes
        } else {
            64 * 1024 * 1024
        }
    } else if is_private_kind(kind) {
        CHAT_CAP_BYTES
    } else {
        IMAGE_CAP_BYTES
    }
}

fn extension_for_mime(mime: &str) -> Option<&'static str> {
    let m = mime.to_lowercase();
    let base = m.split(';').next().unwrap_or("").trim();
    match base {
        "image/jpeg" | "image/jpg" => Some(".jpg"),
        "image/png" => Some(".png"),
        "image/webp" => Some(".webp"),
        "image/gif" => Some(".gif"),
        "video/mp4" => Some(".mp4"),
        "video/quicktime" => Some(".mov"),
        "video/webm" => Some(".webm"),
        "audio/mpeg" | "audio/mp3" => Some(".mp3"),
        "audio/mp4" | "audio/m4a" | "audio/x-m4a" => Some(".m4a"),
        "audio/wav" | "audio/x-wav" => Some(".wav"),
        "application/pdf" => Some(".pdf"),
        _ => None,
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

fn public_url_for(state: &AppState, kind: &str, object_key: &str) -> String {
    if is_private_kind(kind) {
        let filename = object_key.rsplit('/').next().unwrap_or(object_key);
        return format!(
            "{}/api/v1/media/private/{filename}",
            state.cfg.public_base_url
        );
    }
    if !state.cfg.storage_public_base_url.is_empty() {
        format!("{}/{object_key}", state.cfg.storage_public_base_url)
    } else {
        format!(
            "{}/{}/{}",
            state.cfg.storage_endpoint, state.cfg.storage_bucket, object_key
        )
    }
}

/// (host, uri-path) for SigV4 signing, honoring path prefix of the endpoint.
fn host_and_uri(state: &AppState, object_key: &str) -> (String, String) {
    let endpoint = state.cfg.storage_endpoint.trim_end_matches('/');
    let without_scheme = endpoint
        .strip_prefix("https://")
        .or_else(|| endpoint.strip_prefix("http://"))
        .unwrap_or(endpoint);
    let (host_part, path_part) = match without_scheme.find('/') {
        Some(idx) => (&without_scheme[..idx], &without_scheme[idx..]),
        None => (without_scheme, ""),
    };
    if state.cfg.storage_virtual_host {
        (
            format!("{}.{host_part}", state.cfg.storage_bucket),
            format!("{path_part}/{object_key}"),
        )
    } else {
        (
            host_part.to_string(),
            format!("{path_part}/{}/{}", state.cfg.storage_bucket, object_key),
        )
    }
}

fn sha256_hex(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

fn hmac_sha256(key: &[u8], data: &[u8]) -> Vec<u8> {
    let mut mac = HmacSha256::new_from_slice(key).expect("hmac key accepts any length");
    mac.update(data);
    mac.finalize().into_bytes().to_vec()
}

fn rfc3986_encode(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for b in value.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn amz_dates() -> (String, String) {
    let now = Utc::now();
    (
        now.format("%Y%m%dT%H%M%SZ").to_string(),
        now.format("%Y%m%d").to_string(),
    )
}

fn signing_key(secret: &str, date: &str, region: &str) -> Vec<u8> {
    let k_date = hmac_sha256(format!("AWS4{secret}").as_bytes(), date.as_bytes());
    let k_region = hmac_sha256(&k_date, region.as_bytes());
    let k_service = hmac_sha256(&k_region, b"s3");
    hmac_sha256(&k_service, b"aws4_request")
}

/// Build a presigned URL (query-string SigV4) for `method` on `object_key`.
fn presign_url(
    state: &AppState,
    method: &str,
    object_key: &str,
    content_type: Option<&str>,
    ttl_secs: i64,
) -> String {
    let access = state.cfg.storage_access_key_id.clone().unwrap_or_default();
    let secret = state.cfg.storage_secret_access_key.clone().unwrap_or_default();
    let region = state.cfg.storage_region.clone();
    let (host, uri) = host_and_uri(state, object_key);
    let (amz_date, date_stamp) = amz_dates();
    let scope = format!("{date_stamp}/{region}/s3/aws4_request");
    let credential = format!("{access}/{scope}");

    // Signed headers: host always; content-type for PUT (client must send it).
    let mut canonical_headers = format!("host:{host}\n");
    let mut signed_headers = "host".to_string();
    if let Some(ct) = content_type {
        canonical_headers = format!("content-type:{ct}\n{canonical_headers}");
        signed_headers = "content-type;host".to_string();
    }

    let mut params: Vec<(String, String)> = vec![
        ("X-Amz-Algorithm".into(), "AWS4-HMAC-SHA256".into()),
        ("X-Amz-Credential".into(), credential),
        ("X-Amz-Date".into(), amz_date.clone()),
        ("X-Amz-Expires".into(), ttl_secs.to_string()),
        ("X-Amz-SignedHeaders".into(), signed_headers.clone()),
    ];
    params.sort_by(|a, b| a.0.cmp(&b.0));
    let canonical_query = params
        .iter()
        .map(|(k, v)| format!("{}={}", rfc3986_encode(k), rfc3986_encode(v)))
        .collect::<Vec<_>>()
        .join("&");

    let canonical_request = format!(
        "{method}\n{uri}\n{canonical_query}\n{canonical_headers}\n{signed_headers}\nUNSIGNED-PAYLOAD"
    );
    let string_to_sign = format!(
        "AWS4-HMAC-SHA256\n{amz_date}\n{scope}\n{}",
        sha256_hex(canonical_request.as_bytes())
    );
    let signature = {
        let key = signing_key(&secret, &date_stamp, &region);
        let mac_bytes = hmac_sha256(&key, string_to_sign.as_bytes());
        mac_bytes.iter().map(|b| format!("{b:02x}")).collect::<String>()
    };

    format!(
        "https://{host}{uri}?{canonical_query}&X-Amz-Signature={signature}"
    )
}

/// Signed HEAD request (Authorization header) to verify an uploaded object.
async fn head_object(
    state: &AppState,
    object_key: &str,
) -> Result<(u16, Option<i64>), ApiError> {
    let access = state.cfg.storage_access_key_id.clone().unwrap_or_default();
    let secret = state.cfg.storage_secret_access_key.clone().unwrap_or_default();
    let region = state.cfg.storage_region.clone();
    let (host, uri) = host_and_uri(state, object_key);
    let (amz_date, date_stamp) = amz_dates();
    let scope = format!("{date_stamp}/{region}/s3/aws4_request");
    let signed_headers = "host;x-amz-content-sha256;x-amz-date";
    let canonical_headers =
        format!("host:{host}\nx-amz-content-sha256:UNSIGNED-PAYLOAD\nx-amz-date:{amz_date}\n");
    let canonical_request = format!(
        "HEAD\n{uri}\n\n{canonical_headers}\n{signed_headers}\nUNSIGNED-PAYLOAD"
    );
    let string_to_sign = format!(
        "AWS4-HMAC-SHA256\n{amz_date}\n{scope}\n{}",
        sha256_hex(canonical_request.as_bytes())
    );
    let key = signing_key(&secret, &date_stamp, &region);
    let signature = hmac_sha256(&key, string_to_sign.as_bytes())
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect::<String>();
    let authorization = format!(
        "AWS4-HMAC-SHA256 Credential={access}/{scope}, SignedHeaders={signed_headers}, Signature={signature}"
    );
    let url = format!("https://{host}{uri}");
    let resp = state
        .http
        .head(&url)
        .header("Authorization", authorization)
        .header("x-amz-content-sha256", "UNSIGNED-PAYLOAD")
        .header("x-amz-date", amz_date)
        .send()
        .await
        .map_err(|_| ApiError::BadGateway("storage_head_failed".to_string()))?;
    let status = resp.status().as_u16();
    let len = resp
        .headers()
        .get("content-length")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<i64>().ok());
    Ok((status, len))
}

async fn delete_object(state: &AppState, object_key: &str) -> Result<u16, ApiError> {
    let access = state.cfg.storage_access_key_id.clone().unwrap_or_default();
    let secret = state.cfg.storage_secret_access_key.clone().unwrap_or_default();
    let region = state.cfg.storage_region.clone();
    let (host, uri) = host_and_uri(state, object_key);
    let (amz_date, date_stamp) = amz_dates();
    let scope = format!("{date_stamp}/{region}/s3/aws4_request");
    let signed_headers = "host;x-amz-content-sha256;x-amz-date";
    let canonical_headers =
        format!("host:{host}\nx-amz-content-sha256:UNSIGNED-PAYLOAD\nx-amz-date:{amz_date}\n");
    let canonical_request = format!(
        "DELETE\n{uri}\n\n{canonical_headers}\n{signed_headers}\nUNSIGNED-PAYLOAD"
    );
    let string_to_sign = format!(
        "AWS4-HMAC-SHA256\n{amz_date}\n{scope}\n{}",
        sha256_hex(canonical_request.as_bytes())
    );
    let key = signing_key(&secret, &date_stamp, &region);
    let signature = hmac_sha256(&key, string_to_sign.as_bytes())
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect::<String>();
    let authorization = format!(
        "AWS4-HMAC-SHA256 Credential={access}/{scope}, SignedHeaders={signed_headers}, Signature={signature}"
    );
    let url = format!("https://{host}{uri}");
    let resp = state
        .http
        .delete(&url)
        .header("Authorization", authorization)
        .header("x-amz-content-sha256", "UNSIGNED-PAYLOAD")
        .header("x-amz-date", amz_date)
        .send()
        .await
        .map_err(|_| ApiError::BadGateway("storage_delete_failed".to_string()))?;
    Ok(resp.status().as_u16())
}

/// Deletes S3 objects whose media_assets row was soft-deleted (e.g. account
/// deletion), then marks them purged. Run periodically from main's loop.
pub(crate) async fn purge_deleted_media(state: &AppState) -> usize {
    if !storage_configured(state) {
        return 0;
    }
    let rows: Vec<(String, String)> = sqlx::query_as(
        "SELECT id::text, object_key FROM media_assets \
         WHERE deleted_at IS NOT NULL AND purged_at IS NULL ORDER BY deleted_at LIMIT 100",
    )
    .fetch_all(&state.db)
    .await
    .unwrap_or_default();
    let mut purged = 0usize;
    for (id, object_key) in rows {
        match delete_object(state, &object_key).await {
            Ok(status) if (200..300).contains(&status) || status == 404 => {
                if let Ok(uid) = uuid::Uuid::parse_str(&id) {
                    let _ = sqlx::query("UPDATE media_assets SET purged_at = NOW() WHERE id = $1")
                        .bind(uid)
                        .execute(&state.db)
                        .await;
                }
                purged += 1;
            }
            Ok(status) => {
                log::warn!("media purge delete failed status={status} key={object_key}");
            }
            Err(e) => {
                log::warn!("media purge delete failed key={object_key}: {e}");
            }
        }
    }
    purged
}

#[derive(Deserialize)]
pub struct PresignRequest {
    #[serde(alias = "type")]
    pub upload_type: Option<String>,
    pub kind: Option<String>,
    #[serde(alias = "contentType")]
    pub content_type: Option<String>,
    #[serde(alias = "sizeBytes")]
    pub size_bytes: Option<i64>,
}

pub async fn presign(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<PresignRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    check_rate_limit(&state, "upload", &auth.id, 300, 3600).await?;
    if !storage_configured(&state) {
        log::warn!("presign requested but storage is not configured (STORAGE_UPLOAD_* missing)");
        return Err(ApiError::NotImplemented("direct_upload_not_available".to_string()));
    }
    let kind = body
        .kind
        .clone()
        .or_else(|| body.upload_type.clone())
        .unwrap_or_else(|| "product".to_string())
        .trim()
        .to_lowercase();
    if !ALLOWED_TYPES.contains(&kind.as_str()) {
        return Err(bad_request("invalid_upload_type"));
    }
    let content_type = body
        .content_type
        .clone()
        .unwrap_or_default()
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_lowercase();
    if content_type.is_empty() || !is_allowed_mime(&content_type) {
        return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
    }
    let Some(ext) = extension_for_mime(&content_type) else {
        return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
    };
    if ext == ".pdf" && !is_private_kind(&kind) {
        return Err(ApiError::UnsupportedMediaType("unsupported_file_type".to_string()));
    }
    let size = body.size_bytes.unwrap_or(0);
    let cap = cap_for_kind(&state, &kind);
    if size <= 0 {
        return Err(bad_request("invalid_size"));
    }
    if size > cap {
        return Err(bad_request("file_too_large"));
    }
    // Daily upload quota reserved in Postgres (works without Redis).
    // Reservation + asset rows are written in one transaction so a failed
    // insert never leaks a reservation (or quota) behind.
    let mut tx = state.db.begin().await?;
    let quota_mb = state.cfg.upload_daily_quota_mb;
    if quota_mb > 0 {
        let reserved: bool = sqlx::query_scalar(
            "SELECT reserve_upload_bytes($1, $2, $3)",
        )
        .bind(&auth.id)
        .bind(size)
        .bind(quota_mb * 1024 * 1024)
        .fetch_one(&mut *tx)
        .await?;
        if !reserved {
            return Err(ApiError::RateLimited("too_many_uploads".to_string()));
        }
    }

    let stored_name = format!("{}{}", Uuid::new_v4().simple(), ext);
    let object_key = if is_private_kind(&kind) {
        format!("private/{stored_name}")
    } else {
        format!("{kind}/{stored_name}")
    };
    let public_url = public_url_for(&state, &kind, &object_key);
    let ttl = state.cfg.storage_presign_ttl_secs;
    let expires_at = Utc::now() + chrono::Duration::seconds(ttl);

    sqlx::query(
        "INSERT INTO upload_reservations (object_key, user_id, kind, content_type, byte_size, public_url, expires_at) \
         VALUES ($1,$2,$3,$4,$5,$6,$7)",
    )
    .bind(&object_key)
    .bind(&auth.id)
    .bind(&kind)
    .bind(&content_type)
    .bind(size)
    .bind(&public_url)
    .bind(expires_at)
    .execute(&mut *tx)
    .await?;
    sqlx::query(
        "INSERT INTO media_assets (storage_kind, bucket, object_key, public_url, owner_id, kind, byte_size, mime_type) \
         VALUES ('s3',$1,$2,$3,$4,$5,$6,$7)",
    )
    .bind(&state.cfg.storage_bucket)
    .bind(&object_key)
    .bind(&public_url)
    .bind(&auth.id)
    .bind(&kind)
    .bind(size)
    .bind(&content_type)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;

    let upload_url = presign_url(&state, "PUT", &object_key, Some(&content_type), ttl);
    Ok(HttpResponse::Ok().json(json!({
        "upload_url": upload_url,
        "object_key": object_key,
        "public_url": public_url,
        "content_type": content_type,
        "method": "PUT",
        "expires_in": ttl,
        "max_bytes": cap,
    })))
}

#[derive(Deserialize)]
pub struct CompleteRequest {
    #[serde(alias = "objectKey")]
    pub object_key: Option<String>,
    #[serde(alias = "sizeBytes")]
    pub size_bytes: Option<i64>,
}

pub async fn complete(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<CompleteRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    if !storage_configured(&state) {
        return Err(ApiError::NotImplemented("direct_upload_not_available".to_string()));
    }
    let object_key = body
        .object_key
        .clone()
        .unwrap_or_default()
        .trim()
        .to_string();
    if object_key.is_empty() {
        return Err(bad_request("invalid_object_key"));
    }
    let row: Option<(String, i64, String, Option<chrono::DateTime<Utc>>)> = sqlx::query_as(
        "SELECT user_id, byte_size, public_url, completed_at FROM upload_reservations WHERE object_key = $1",
    )
    .bind(&object_key)
    .fetch_optional(&state.db)
    .await?;
    let Some((owner, reserved_size, public_url, completed_at)) = row else {
        return Err(not_found("reservation_not_found"));
    };
    if owner != auth.id {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    // Idempotent: a previous complete (client retry) returns the stored URL.
    if completed_at.is_some() {
        return Ok(HttpResponse::Ok().json(json!({
            "cdn_url": public_url,
            "url": public_url,
            "object_key": object_key,
            "byte_size": reserved_size,
        })));
    }

    let (status, actual_len) = head_object(&state, &object_key).await?;
    if status == 404 {
        return Err(not_found("object_not_uploaded"));
    }
    if !(200..300).contains(&status) {
        return Err(ApiError::BadGateway("storage_head_failed".to_string()));
    }
    let actual_size = actual_len.unwrap_or(reserved_size);
    if actual_size != reserved_size {
        return Err(ApiError::Conflict("size_mismatch".to_string()));
    }
    if let Some(expected) = body.size_bytes {
        if expected > 0 && expected != actual_size {
            return Err(ApiError::Conflict("size_mismatch".to_string()));
        }
    }

    sqlx::query("UPDATE upload_reservations SET completed_at = NOW() WHERE object_key = $1")
        .bind(&object_key)
        .execute(&state.db)
        .await?;
    sqlx::query("UPDATE media_assets SET byte_size = $2 WHERE object_key = $1 AND deleted_at IS NULL")
        .bind(&object_key)
        .bind(actual_size)
        .execute(&state.db)
        .await?;

    Ok(HttpResponse::Ok().json(json!({
        "cdn_url": public_url,
        "url": public_url,
        "object_key": object_key,
        "byte_size": actual_size,
    })))
}

pub async fn private_file(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    if !storage_configured(&state) {
        return Err(ApiError::NotImplemented("direct_upload_not_available".to_string()));
    }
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
    let object_key = format!("private/{filename}");
    let url = presign_url(&state, "GET", &object_key, None, 300);
    Ok(HttpResponse::Found()
        .insert_header((actix_web::http::header::LOCATION, url))
        .finish())
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/media/presign", web::post().to(presign))
        .route("/api/v1/media/complete", web::post().to(complete))
        .route("/api/v1/media/private/{filename}", web::get().to(private_file));
}
