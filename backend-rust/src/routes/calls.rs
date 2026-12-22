use actix_web::{web, HttpResponse};
use chrono::Utc;
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{check_rate_limit, require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::state::AppState;

const CALL_COLUMNS: &str = "id, channel, caller_id, callee_id, call_type, status, \
    created_at, accepted_at, ended_at, duration_seconds, ring_expires_at";

async fn load_call(state: &AppState, id: i64) -> ApiResult<Value> {
    sqlx::query_scalar::<_, Value>(&format!(
        "SELECT row_to_json(c) FROM (SELECT {CALL_COLUMNS} FROM calls c WHERE c.id = $1) c"
    ))
    .bind(id)
    .fetch_optional(&state.db)
    .await?
    .ok_or_else(|| not_found("call_not_found"))
}

#[derive(Deserialize)]
pub struct InitiateRequest {
    pub callee_id: Option<String>,
    #[serde(alias = "calleeId")]
    pub callee_id_camel: Option<String>,
    pub call_type: Option<String>,
    #[serde(alias = "callType")]
    pub call_type_camel: Option<String>,
}

pub async fn initiate(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<InitiateRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let callee_id = body
        .callee_id
        .as_deref()
        .or(body.callee_id_camel.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    if callee_id.is_empty() || callee_id == auth.id {
        return Err(bad_request("invalid_callee"));
    }
    let call_type = body
        .call_type
        .clone()
        .or_else(|| body.call_type_camel.clone())
        .unwrap_or_else(|| "voice".to_string());
    if call_type != "voice" && call_type != "video" {
        return Err(bad_request("invalid_call_type"));
    }
    let exists: bool = sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM merchants WHERE id = $1)")
        .bind(&callee_id)
        .fetch_one(&state.db)
        .await?;
    if !exists {
        return Err(not_found("user_not_found"));
    }
    let channel = Uuid::new_v4().to_string();
    let id: i64 = sqlx::query_scalar(
        "INSERT INTO calls (channel, caller_id, callee_id, call_type, status, ring_expires_at) \
         VALUES ($1,$2,$3,$4,'ringing', NOW() + INTERVAL '45 seconds') RETURNING id",
    )
    .bind(&channel)
    .bind(&auth.id)
    .bind(&callee_id)
    .bind(&call_type)
    .fetch_one(&state.db)
    .await?;
    let call = load_call(&state, id).await?;
    Ok(HttpResponse::Ok().json(call))
}

#[derive(Deserialize)]
pub struct RespondRequest {
    pub action: String,
}

pub async fn respond(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<i64>,
    body: web::Json<RespondRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let id = path.into_inner();
    let call = load_call(&state, id).await?;
    if call.get("callee_id").and_then(Value::as_str) != Some(auth.id.as_str()) {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    match body.action.trim() {
        "accept" => {
            sqlx::query(
                "UPDATE calls SET status = 'accepted', accepted_at = NOW() WHERE id = $1 AND status = 'ringing'",
            )
            .bind(id)
            .execute(&state.db)
            .await?;
        }
        "decline" => {
            sqlx::query(
                "UPDATE calls SET status = 'declined', ended_at = NOW() WHERE id = $1 AND status = 'ringing'",
            )
            .bind(id)
            .execute(&state.db)
            .await?;
        }
        _ => return Err(bad_request("invalid_action")),
    }
    let updated = load_call(&state, id).await?;
    Ok(HttpResponse::Ok().json(updated))
}

pub async fn end(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<i64>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let id = path.into_inner();
    let call = load_call(&state, id).await?;
    let is_party = [call.get("caller_id"), call.get("callee_id")]
        .iter()
        .any(|v| v.and_then(Value::as_str) == Some(auth.id.as_str()));
    if !is_party {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    sqlx::query(
        "UPDATE calls SET status = 'ended', ended_at = NOW(), \
         duration_seconds = CASE WHEN accepted_at IS NOT NULL \
           THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW() - accepted_at))::int) \
           ELSE duration_seconds END \
         WHERE id = $1 AND status IN ('ringing','accepted')",
    )
    .bind(id)
    .execute(&state.db)
    .await?;
    let updated = load_call(&state, id).await?;
    Ok(HttpResponse::Ok().json(updated))
}

pub async fn history(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let calls: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(c) FROM (SELECT {CALL_COLUMNS} FROM calls c \
         WHERE c.caller_id = $1 OR c.callee_id = $1 \
         ORDER BY c.created_at DESC LIMIT 50) c"
    ))
    .bind(&auth.id)
    .fetch_all(&state.db)
    .await?;
    let count = calls.len();
    Ok(HttpResponse::Ok().json(json!({"calls": calls, "count": count})))
}

#[derive(Deserialize)]
pub struct AgoraTokenRequest {
    pub channel: Option<String>,
    pub channel_name: Option<String>,
    #[serde(alias = "channelName")]
    pub channel_name_camel: Option<String>,
    pub uid: Option<u32>,
    pub role: Option<String>,
}

pub async fn agora_token(
    state: web::Data<AppState>,
    req: actix_web::HttpRequest,
    auth: AuthUser,
    body: web::Json<AgoraTokenRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    check_rate_limit(&state, "agora", &auth.id, 30, 60).await?;
    let _ = req;
    let _ = body;
    // Agora RTC access-token packing (dynamic-key HMAC) is not implemented
    // yet; fail loudly instead of issuing a bare app-id (which clients
    // cannot join a secured channel with).
    let _ = (&state.cfg.agora_app_id, &state.cfg.agora_app_certificate);
    Err(ApiError::NotImplemented("agora_token_not_implemented".to_string()))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/calls/initiate", web::post().to(initiate))
        .route("/api/v1/calls/{id}/respond", web::post().to(respond))
        .route("/api/v1/calls/{id}/end", web::post().to(end))
        .route("/api/v1/calls/history", web::get().to(history))
        .route("/api/v1/agora/token", web::post().to(agora_token));
}

// Helper kept for symmetry with the C++ service layer timestamps.
pub fn now_ms() -> i64 {
    Utc::now().timestamp_millis()
}
