use actix_web::{web, HttpResponse};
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
    check_rate_limit(&state, "call", &auth.id, 10, 60).await?;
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
    let exists: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM merchants WHERE id = $1 AND NOT is_banned)",
    )
    .bind(&callee_id)
    .fetch_one(&state.db)
    .await?;
    if !exists {
        return Err(not_found("user_not_found"));
    }
    let busy: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM calls WHERE status = 'ringing' \
         AND ring_expires_at > NOW() AND (caller_id = $1 OR callee_id = $1))",
    )
    .bind(&callee_id)
    .fetch_one(&state.db)
    .await?;
    if busy {
        return Err(ApiError::Conflict("callee_busy".to_string()));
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

    let caller_row: Option<(String, String)> =
        sqlx::query_as("SELECT name, avatar_uri FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_optional(&state.db)
            .await
            .unwrap_or_default();
    let (caller_name, caller_avatar) =
        caller_row.unwrap_or_else(|| ("User".to_string(), String::new()));
    let incoming_frame = json!({
        "type": "signal",
        "fromUserId": auth.id,
        "fromUserName": caller_name,
        "signalType": "call_incoming",
        "payload": {"callId": id.to_string(), "callType": call_type, "roomName": channel},
        "callType": call_type,
        "roomName": channel,
        "callId": id.to_string(),
    });
    crate::routes::chat_ws::push_to_user(&state, &callee_id, &incoming_frame.to_string());
    let push_state = state.clone();
    let push_callee = callee_id.clone();
    let push_caller_name = caller_name.clone();
    let push_body = if call_type == "video" {
        "Incoming video call"
    } else {
        "Incoming voice call"
    };
    let push_data = json!({
        "type": "call_incoming",
        "call_id": id.to_string(),
        "channel": channel,
        "call_type": call_type,
        "actor_id": auth.id,
        "actor_name": caller_name,
        "actor_avatar": caller_avatar,
    });
    tokio::spawn(async move {
        crate::push::send_to_user(
            &push_state,
            &push_callee,
            &push_caller_name,
            push_body,
            push_data,
        )
        .await;
    });

    let call = load_call(&state, id).await?;
    Ok(HttpResponse::Ok().json(json!({"call": call})))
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
    let action = body.action.trim();
    let updated_rows = match action {
        "accept" => {
            sqlx::query(
                "UPDATE calls SET status = 'accepted', accepted_at = NOW() \
                 WHERE id = $1 AND status = 'ringing' \
                   AND (ring_expires_at IS NULL OR ring_expires_at > NOW())",
            )
            .bind(id)
            .execute(&state.db)
            .await?
            .rows_affected()
        }
        "decline" => {
            sqlx::query(
                "UPDATE calls SET status = 'declined', ended_at = NOW() \
                 WHERE id = $1 AND status = 'ringing' \
                   AND (ring_expires_at IS NULL OR ring_expires_at > NOW())",
            )
            .bind(id)
            .execute(&state.db)
            .await?
            .rows_affected()
        }
        _ => return Err(bad_request("invalid_action")),
    };
    if updated_rows == 0 && call.get("status").and_then(Value::as_str) == Some("ringing") {
        return Err(ApiError::Conflict("call_expired".to_string()));
    }
    let caller_id = call
        .get("caller_id")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    if updated_rows > 0 && !caller_id.is_empty() {
        let signal_type = if body.action.trim() == "accept" {
            "call_accepted"
        } else {
            "call_declined"
        };
        let frame = json!({
            "type": "signal",
            "fromUserId": auth.id,
            "signalType": signal_type,
            "payload": {},
            "callId": id.to_string(),
        });
        crate::routes::chat_ws::push_to_user(&state, &caller_id, &frame.to_string());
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
    // A never-answered outgoing call ends as 'missed', not 'ended'.
    let was_ringing = call.get("status").and_then(Value::as_str) == Some("ringing");
    let target_status = if was_ringing { "missed" } else { "ended" };
    sqlx::query(
        "UPDATE calls SET status = $2, ended_at = NOW(), \
         duration_seconds = CASE WHEN accepted_at IS NOT NULL \
           THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW() - accepted_at))::int) \
           ELSE duration_seconds END \
         WHERE id = $1 AND status IN ('ringing','accepted')",
    )
    .bind(id)
    .bind(target_status)
    .execute(&state.db)
    .await?;
    let other_party = if call.get("caller_id").and_then(Value::as_str) == Some(auth.id.as_str()) {
        call.get("callee_id")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_string()
    } else {
        call.get("caller_id")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_string()
    };
    if !other_party.is_empty() {
        let frame = json!({
            "type": "signal",
            "fromUserId": auth.id,
            "signalType": "hangup",
            "payload": {},
            "callId": id.to_string(),
        });
        crate::routes::chat_ws::push_to_user(&state, &other_party, &frame.to_string());
    }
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

pub async fn ice_servers(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let mut servers = vec![
        json!({"urls": ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302", "stun:stun2.l.google.com:19302"]}),
    ];
    if !state.cfg.turn_urls.is_empty() {
        if let (Some(username), Some(credential)) = (&state.cfg.turn_user, &state.cfg.turn_pass) {
            servers.push(json!({
                "urls": state.cfg.turn_urls,
                "username": username,
                "credential": credential,
            }));
        } else {
            // Never offer an unauthenticated TURN server: it would fail
            // allocation and only add delay/failure noise to call setup.
            log::warn!("TURN_URLS is set but TURN_USER/TURN_PASS are missing; TURN omitted from iceServers");
        }
    }
    Ok(HttpResponse::Ok().json(json!({"iceServers": servers})))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/calls/initiate", web::post().to(initiate))
        .route("/api/v1/calls/ice-servers", web::get().to(ice_servers))
        .route("/api/v1/calls/{id}/respond", web::post().to(respond))
        .route("/api/v1/calls/{id}/end", web::post().to(end))
        .route("/api/v1/calls/history", web::get().to(history));
}
