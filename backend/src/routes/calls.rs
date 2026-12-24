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

    // Notify the callee: live WS signal + FCM push (background wake-up).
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
    let app_id = state
        .cfg
        .agora_app_id
        .clone()
        .ok_or_else(|| ApiError::NotImplemented("agora_not_configured".to_string()))?;
    let cert = state
        .cfg
        .agora_app_certificate
        .clone()
        .ok_or_else(|| ApiError::NotImplemented("agora_not_configured".to_string()))?;
    let channel = body
        .channel
        .clone()
        .or_else(|| body.channel_name.clone())
        .or_else(|| body.channel_name_camel.clone())
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| bad_request("invalid_channel"))?;
    let authorized: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM calls WHERE channel = $1 AND (caller_id = $2 OR callee_id = $2))",
    )
    .bind(&channel)
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    if !authorized {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    let uid = body.uid.unwrap_or(0);
    let publisher = !matches!(
        body.role.as_deref(),
        Some("audience") | Some("subscriber") | Some("viewer")
    );
    let expires_in: u32 = 3600;
    let token = build_agora_token(&app_id, &cert, &channel, uid, expires_in, publisher);
    Ok(HttpResponse::Ok().json(json!({
        "token": token,
        "app_id": app_id,
        "channel_name": channel,
        "uid": uid,
        "expires_in": expires_in,
    })))
}

fn pack_u16(buf: &mut Vec<u8>, v: u16) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn pack_u32(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn pack_str(buf: &mut Vec<u8>, s: &str) {
    pack_u16(buf, s.len() as u16);
    buf.extend_from_slice(s.as_bytes());
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in data {
        crc ^= b as u32;
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}

/// Agora AccessToken2 (RTC service): signature = HMAC-SHA256(cert, packed),
/// token = "1" + base64(signature || crc32(appId) || crc32(channel) ||
/// uint16(len) || content).
fn build_agora_token(
    app_id: &str,
    cert: &str,
    channel: &str,
    uid: u32,
    ttl_secs: u32,
    publisher: bool,
) -> String {
    use base64::Engine;
    use hmac::{Hmac, Mac};
    use sha2::Sha256;
    type HmacSha256 = Hmac<Sha256>;

    let now = Utc::now().timestamp().max(0) as u32;
    let expire = now + ttl_secs;
    let salt: u32 = rand::random();
    // RtcService (type 1): privileges 1=join, 2=publish audio, 3=publish video.
    let mut privileges: Vec<(u16, u32)> = vec![(1, expire)];
    if publisher {
        privileges.push((2, expire));
        privileges.push((3, expire));
    }
    let mut svc = Vec::new();
    pack_u16(&mut svc, 1);
    pack_u16(&mut svc, privileges.len() as u16);
    for (k, v) in &privileges {
        pack_u16(&mut svc, *k);
        pack_u32(&mut svc, *v);
    }
    pack_str(&mut svc, channel);
    let uid_str = if uid == 0 {
        String::new()
    } else {
        uid.to_string()
    };
    pack_str(&mut svc, &uid_str);

    let mut content = Vec::new();
    pack_u32(&mut content, salt);
    pack_u32(&mut content, now);
    pack_u16(&mut content, 1);
    content.extend_from_slice(&svc);

    let mut sig_msg = Vec::new();
    pack_str(&mut sig_msg, app_id);
    pack_u32(&mut sig_msg, now);
    pack_u32(&mut sig_msg, salt);
    pack_u16(&mut sig_msg, 1);
    sig_msg.extend_from_slice(&svc);
    let mut mac = HmacSha256::new_from_slice(cert.as_bytes()).expect("hmac key");
    mac.update(&sig_msg);
    let signature = mac.finalize().into_bytes();

    let mut msg = Vec::new();
    msg.extend_from_slice(&signature);
    pack_u32(&mut msg, crc32(app_id.as_bytes()));
    pack_u32(&mut msg, crc32(channel.as_bytes()));
    pack_u16(&mut msg, content.len() as u16);
    msg.extend_from_slice(&content);
    format!(
        "1{}",
        base64::engine::general_purpose::STANDARD.encode(&msg)
    )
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
            servers.push(json!({"urls": state.cfg.turn_urls}));
        }
    }
    Ok(HttpResponse::Ok().json(json!({"iceServers": servers})))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/calls/initiate", web::post().to(initiate))
        .route("/api/v1/calls/ice-servers", web::get().to(ice_servers))
        .route("/api/v1/calls/{id}/respond", web::post().to(respond))
        .route("/api/v1/calls/{id}/end", web::post().to(end))
        .route("/api/v1/calls/history", web::get().to(history))
        .route("/api/v1/agora/token", web::post().to(agora_token));
}
