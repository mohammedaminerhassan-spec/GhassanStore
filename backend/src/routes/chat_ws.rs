use std::collections::HashSet;
use std::time::{Duration, Instant};

use actix_web::{web, HttpRequest, HttpResponse};
use actix_ws::Message;
use futures_util::StreamExt;
use serde_json::{json, Value};
use tokio::sync::mpsc;
use uuid::Uuid;

use crate::auth::decode_access_token;
use crate::error::ApiError;
use crate::routes::conversations::{persist_message, OutgoingMessage};
use crate::state::AppState;

fn error_token(err: &ApiError) -> String {
    match err {
        ApiError::BadRequest(m)
        | ApiError::Forbidden(m)
        | ApiError::NotFound(m)
        | ApiError::Conflict(m) => m.clone(),
        ApiError::Unauthorized => "unauthorized".to_string(),
        _ => "internal".to_string(),
    }
}

pub(crate) const WS_FANOUT_CHANNEL: &str = "gs:ws:fanout";
const MAX_WS_FRAME_BYTES: usize = 256 * 1024;
const MAX_SIGNAL_BYTES: usize = 64 * 1024;

fn deliver_local(state: &AppState, user_id: &str, text: &str) {
    let senders: Vec<mpsc::Sender<String>> = {
        let registry = state.ws_senders.lock().unwrap_or_else(|e| e.into_inner());
        registry
            .get(user_id)
            .map(|entries| entries.iter().map(|(_, _, tx)| tx.clone()).collect())
            .unwrap_or_default()
    };
    for sender in senders {
        let _ = sender.try_send(text.to_string());
    }
}

fn publish_fanout(state: &AppState, user_id: &str, text: &str) {
    let Some(mut conn) = state.redis.clone() else {
        return;
    };
    let payload = json!({
        "inst": state.instance_id,
        "user": user_id,
        "text": text,
    })
    .to_string();
    tokio::spawn(async move {
        let _: Result<usize, redis::RedisError> = redis::cmd("PUBLISH")
            .arg(WS_FANOUT_CHANNEL)
            .arg(payload)
            .query_async(&mut conn)
            .await;
    });
}

pub(crate) fn push_to_user(state: &AppState, user_id: &str, text: &str) {
    deliver_local(state, user_id, text);
    publish_fanout(state, user_id, text);
}

/// Subscribes to the Redis fan-out channel and delivers frames published by
/// other instances. Runs forever (reconnecting); no-op without a Redis URL.
pub(crate) async fn run_fanout_subscriber(state: AppState) {
    let Some(url) = state.cfg.redis_url.clone() else {
        return;
    };
    loop {
        match fanout_connect(&state, &url).await {
            Ok(()) => log::warn!("ws fan-out subscription ended, reconnecting"),
            Err(e) => log::warn!("ws fan-out subscription failed: {e}"),
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
}

async fn fanout_connect(state: &AppState, url: &str) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let client = redis::Client::open(url.to_string())?;
    let mut pubsub = client.get_async_pubsub().await?;
    pubsub.subscribe(WS_FANOUT_CHANNEL).await?;
    let mut stream = pubsub.on_message();
    while let Some(msg) = stream.next().await {
        let Ok(payload) = msg.get_payload::<String>() else {
            continue;
        };
        let Ok(v) = serde_json::from_str::<Value>(&payload) else {
            continue;
        };
        if v.get("inst").and_then(Value::as_str) == Some(state.instance_id.as_str()) {
            continue;
        }
        let (Some(user), Some(text)) = (
            v.get("user").and_then(Value::as_str),
            v.get("text").and_then(Value::as_str),
        ) else {
            continue;
        };
        deliver_local(state, user, text);
    }
    Ok(())
}

fn field<'a>(value: &'a Value, snake: &str, camel: &str) -> Option<&'a Value> {
    value.get(snake).or_else(|| value.get(camel))
}

async fn handle_chat_text(
    state: &AppState,
    user_id: &str,
    subscribed: &mut HashSet<String>,
    last_typing: &mut Instant,
    text: &str,
    out: &mpsc::Sender<String>,
) {
    if text.len() > MAX_WS_FRAME_BYTES {
        let _ = out.send(json!({"type": "error", "error": "message_too_large"}).to_string()).await;
        return;
    }
    let parsed: Value = match serde_json::from_str(text) {
        Ok(value) => value,
        Err(_) => {
            let _ = out.send(json!({"type": "error", "error": "invalid_json"}).to_string()).await;
            return;
        }
    };
    let msg_type = parsed.get("type").and_then(Value::as_str).unwrap_or("chat");

    match msg_type {
        "ping" => {
            let _ = out.send(json!({"type": "pong"}).to_string()).await;
        }
        "pong" => {}
        "typing" => {
            let Some(conversation_id) = field(&parsed, "conversation_id", "conversationId")
                .and_then(Value::as_str)
            else {
                return;
            };
            let is_typing = field(&parsed, "is_typing", "isTyping")
                .and_then(Value::as_bool)
                .unwrap_or(true);
            if is_typing {
                // Rate-limit typing frames per connection (they are ephemeral).
                let now = Instant::now();
                if now.duration_since(*last_typing) < Duration::from_millis(250) {
                    return;
                }
                *last_typing = now;
            }
            if let Ok(other) =
                crate::routes::conversations::other_party(state, conversation_id, user_id).await
            {
                push_to_user(
                    state,
                    &other,
                    &json!({
                        "type": "typing",
                        "conversation_id": conversation_id,
                        "conversationId": conversation_id,
                        "user_id": user_id,
                        "userId": user_id,
                        "is_typing": is_typing,
                        "isTyping": is_typing,
                    })
                    .to_string(),
                );
            }
        }
        "subscribe" | "unsubscribe" | "mark_read" => {
            let conversation_id = field(&parsed, "conversation_id", "conversationId")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string();
            let ack_type = format!("{msg_type}_ack");
            if msg_type == "subscribe" {
                if crate::routes::conversations::other_party(state, &conversation_id, user_id)
                    .await
                    .is_ok()
                {
                    subscribed.insert(conversation_id.clone());
                    let _ = out
                        .send(json!({"type": ack_type, "ok": true}).to_string())
                        .await;
                } else {
                    let _ = out
                        .send(json!({"type": ack_type, "ok": false, "error": "forbidden"}).to_string())
                        .await;
                }
            } else if msg_type == "unsubscribe" {
                subscribed.remove(&conversation_id);
                let _ = out
                    .send(json!({"type": ack_type, "ok": true}).to_string())
                    .await;
            } else {
                if crate::routes::conversations::other_party(state, &conversation_id, user_id)
                    .await
                    .is_err()
                {
                    let _ = out
                        .send(json!({"type": ack_type, "ok": false, "error": "forbidden"}).to_string())
                        .await;
                    return;
                }
                let seq: Option<i64> =
                    sqlx::query_scalar("SELECT last_seq FROM conversations WHERE id = $1")
                        .bind(&conversation_id)
                        .fetch_optional(&state.db)
                        .await
                        .ok()
                        .flatten();
                if let Some(seq) = seq {
                    let _ = sqlx::query(
                        "INSERT INTO conversation_reads (conversation_id, user_id, last_read_seq) \
                         VALUES ($1,$2,$3) ON CONFLICT (conversation_id, user_id) \
                         DO UPDATE SET last_read_seq = GREATEST(conversation_reads.last_read_seq, EXCLUDED.last_read_seq), \
                                       updated_at = NOW()",
                    )
                    .bind(&conversation_id)
                    .bind(user_id)
                    .bind(seq)
                    .execute(&state.db)
                    .await;
                }
                let _ = out
                    .send(json!({"type": ack_type, "ok": true}).to_string())
                    .await;
            }
        }
        "signal" => {
            let payload_len = parsed
                .get("payload")
                .map(|p| p.to_string().len())
                .unwrap_or(0);
            if payload_len > MAX_SIGNAL_BYTES {
                let _ = out.send(json!({"type": "error", "error": "signal_too_large"}).to_string()).await;
                return;
            }
            let Some(target) = field(&parsed, "targetUserId", "target_user_id")
                .and_then(Value::as_str)
            else {
                return;
            };
            let authorized: bool = sqlx::query_scalar(
                "SELECT EXISTS(SELECT 1 FROM conversations c \
                  WHERE (c.user1_id = $1 AND c.user2_id = $2) \
                     OR (c.user1_id = $2 AND c.user2_id = $1)) \
                    OR EXISTS(SELECT 1 FROM calls ca \
                  WHERE ((ca.caller_id = $1 AND ca.callee_id = $2) \
                      OR (ca.caller_id = $2 AND ca.callee_id = $1)) \
                    AND ca.status IN ('ringing','accepted'))",
            )
            .bind(user_id)
            .bind(target)
            .fetch_one(&state.db)
            .await
            .unwrap_or(false);
            if !authorized {
                let _ = out.send(json!({"type": "error", "error": "forbidden"}).to_string()).await;
                return;
            }
            let from_user_name: String = sqlx::query_scalar("SELECT name FROM merchants WHERE id = $1")
                .bind(user_id)
                .fetch_optional(&state.db)
                .await
                .ok()
                .flatten()
                .unwrap_or_default();
            let forwarded = json!({
                "type": "signal",
                "fromUserId": user_id,
                "fromUserName": from_user_name,
                "signalType": parsed.get("signalType").cloned().unwrap_or(Value::Null),
                "payload": parsed.get("payload").cloned().unwrap_or(json!({})),
                "callType": parsed.get("callType").cloned().unwrap_or(Value::Null),
                "roomName": parsed.get("roomName").cloned().unwrap_or(Value::Null),
                "callId": parsed.get("callId").or_else(|| parsed.get("call_id")).cloned().unwrap_or(Value::Null),
            });
            push_to_user(state, target, &forwarded.to_string());
        }
        _ => {
            let Some(conversation_id) = field(&parsed, "conversation_id", "conversationId")
                .and_then(Value::as_str)
                .map(str::to_string)
            else {
                let _ = out
                    .send(json!({"type": "error", "error": "invalid_json"}).to_string())
                    .await;
                return;
            };
            let get_str = |snake: &str, camel: &str| -> String {
                field(&parsed, snake, camel)
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_string()
            };
            let text_value = if parsed.get("text").is_some() {
                get_str("text", "text")
            } else {
                get_str("message", "message")
            };
            let outgoing = OutgoingMessage {
                text: text_value,
                message_type: parsed
                    .get("type")
                    .and_then(Value::as_str)
                    .filter(|t| *t != "chat")
                    .map(str::to_string)
                    .or_else(|| {
                        field(&parsed, "message_type", "messageType")
                            .and_then(Value::as_str)
                            .map(str::to_string)
                    })
                    .unwrap_or_else(|| "text".to_string()),
                media_url: get_str("media_url", "mediaUrl"),
                duration_seconds: field(&parsed, "duration_seconds", "durationSeconds")
                    .and_then(Value::as_i64)
                    .unwrap_or(0),
                file_name: get_str("file_name", "fileName"),
                file_size: field(&parsed, "file_size", "fileSize")
                    .and_then(Value::as_i64)
                    .unwrap_or(0),
                mime_type: get_str("mime_type", "mimeType"),
                thumbnail_url: get_str("thumbnail_url", "thumbnailUrl"),
                product: parsed.get("product").cloned(),
                location: parsed.get("location").cloned(),
                idempotency_key: get_str("idempotency_key", "idempotencyKey"),
            };
            match persist_message(state, &conversation_id, user_id, &outgoing).await {
                Ok((message, seq, duplicate)) => {
                    let timestamp = message.get("timestamp").cloned().unwrap_or(Value::Null);
                    let server_id = message.get("id").cloned().unwrap_or(Value::Null);
                    let ack = json!({
                        "type": "msg_ack",
                        "idempotency_key": outgoing.idempotency_key,
                        "server_id": server_id,
                        "conversation_seq": seq,
                        "timestamp": timestamp,
                        "duplicate": duplicate,
                    });
                    let _ = out.send(ack.to_string()).await;
                    if let Ok(other) =
                        crate::routes::conversations::other_party(state, &conversation_id, user_id).await
                    {
                        let frame = json!({
                            "type": "new_message",
                            "conversation_id": conversation_id,
                            "conversationId": conversation_id,
                            "message": message,
                        })
                        .to_string();
                        push_to_user(state, user_id, &frame);
                        push_to_user(state, &other, &frame);
                    }
                }
                Err(err) => {
                    let _ = out
                        .send(json!({"type": "error", "error": error_token(&err)}).to_string())
                        .await;
                }
            }
        }
    }
}

async fn chat_socket(
    state: web::Data<AppState>,
    req: HttpRequest,
    stream: web::Payload,
    analytics_only: bool,
) -> Result<HttpResponse, ApiError> {
    let auth_header = req
        .headers()
        .get("Authorization")
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default()
        .to_string();
    let token = auth_header
        .strip_prefix("Bearer ")
        .unwrap_or("")
        .trim()
        .to_string();

    let (resp, mut session, mut msg_stream) =
        actix_ws::handle(&req, stream).map_err(|_| ApiError::BadRequest("invalid_upgrade".to_string()))?;

    let conn_id = Uuid::new_v4().simple().to_string();
    let max_connections = state.cfg.ws_max_connections;
    actix_web::rt::spawn(async move {
        let user_id: Option<String> = if token.is_empty() {
            None
        } else {
            decode_access_token(
                &state.cfg.jwt_secret,
                &state.cfg.jwt_issuer,
                &state.cfg.jwt_audience,
                &token,
            )
            .ok()
        };
        let Some(user_id) = user_id else {
            let _ = session
                .text(json!({"type": "error", "error": "unauthorized"}).to_string())
                .await;
            let _ = session.close(None).await;
            return;
        };
        if crate::auth::require_active(&state, &user_id).await.is_err() {
            let _ = session
                .text(json!({"type": "error", "error": "account_suspended"}).to_string())
                .await;
            let _ = session.close(None).await;
            return;
        }

        let (kind_count, total_count) = {
            let registry = state.ws_senders.lock().unwrap_or_else(|e| e.into_inner());
            let entries = registry.get(&user_id);
            let kind_count = entries
                .map(|v| v.iter().filter(|(_, is_analytics, _)| *is_analytics == analytics_only).count())
                .unwrap_or(0);
            let total = registry.values().map(|v| v.len()).sum::<usize>();
            (kind_count, total)
        };
        let kind_limit = if analytics_only { 2 } else { 5 };
        if kind_count >= kind_limit || total_count >= max_connections {
            let _ = session
                .text(json!({"type": "error", "error": "rate_limited"}).to_string())
                .await;
            let _ = session.close(None).await;
            return;
        }

        let (tx, mut rx) = mpsc::channel::<String>(32);
        {
            let mut registry = state.ws_senders.lock().unwrap_or_else(|e| e.into_inner());
            registry.entry(user_id.clone()).or_default().push((conn_id.clone(), analytics_only, tx.clone()));
        }

        let _ = session
            .text(json!({"type": "connected", "user_id": user_id}).to_string())
            .await;

        // Presence: notify conversation partners that this user is online.
        if !analytics_only {
            let partners: Vec<String> = sqlx::query_scalar(
                "SELECT DISTINCT CASE WHEN user1_id = $1 THEN user2_id ELSE user1_id END \
                 FROM conversations WHERE user1_id = $1 OR user2_id = $1",
            )
            .bind(&user_id)
            .fetch_all(&state.db)
            .await
            .unwrap_or_default();
            for partner in &partners {
                push_to_user(
                    &state,
                    partner,
                    &json!({"type": "user_online", "userId": user_id}).to_string(),
                );
            }
            // Snapshot: tell the newly connected user which partners are
            // already online on this instance.
            let online_now: Vec<String> = {
                let registry = state.ws_senders.lock().unwrap_or_else(|e| e.into_inner());
                registry.keys().filter(|id| *id != &user_id).cloned().collect()
            };
            for partner in &partners {
                if online_now.contains(partner) {
                    push_to_user(
                        &state,
                        &user_id,
                        &json!({"type": "user_online", "userId": partner}).to_string(),
                    );
                }
            }
        }

        let mut subscribed: HashSet<String> = HashSet::new();
        let mut last_typing = Instant::now() - Duration::from_secs(1);
        let mut last_activity = Instant::now();
        let mut ticker = tokio::time::interval(Duration::from_secs(30));
        let _ = ticker.tick().await;

        let mut auth_expired = false;
        loop {
            tokio::select! {
                maybe_msg = msg_stream.next() => {
                    match maybe_msg {
                        Some(Ok(Message::Text(text))) => {
                            last_activity = Instant::now();
                            if analytics_only {
                                let is_ping = serde_json::from_str::<Value>(&text)
                                    .ok()
                                    .and_then(|v| v.get("type").and_then(Value::as_str).map(str::to_string))
                                    == Some("ping".to_string());
                                if is_ping {
                                    if session.text(json!({"type": "pong"}).to_string()).await.is_err() { break; }
                                } else if session.text(json!({"type": "error", "error": "forbidden"}).to_string()).await.is_err() {
                                    break;
                                }
                            } else {
                                handle_chat_text(&state, &user_id, &mut subscribed, &mut last_typing, &text, &tx).await;
                            }
                        }
                        Some(Ok(Message::Ping(bytes))) => {
                            let _ = session.pong(&bytes).await;
                        }
                        Some(Ok(Message::Pong(_))) => {}
                        Some(Ok(Message::Binary(_))) => {
                            let _ = session.text(json!({"type": "error", "error": "invalid_json"}).to_string()).await;
                        }
                        Some(Ok(Message::Close(_))) | Some(Err(_)) | None => break,
                        Some(Ok(Message::Nop)) => {}
                        Some(Ok(Message::Continuation(_))) => {}
                    }
                }
                maybe_out = rx.recv() => {
                    match maybe_out {
                        Some(text) => {
                            if session.text(text).await.is_err() { break; }
                        }
                        None => break,
                    }
                }
                _ = ticker.tick() => {
                    if last_activity.elapsed() > Duration::from_secs(300) {
                        break;
                    }
                    if decode_access_token(
                        &state.cfg.jwt_secret,
                        &state.cfg.jwt_issuer,
                        &state.cfg.jwt_audience,
                        &token,
                    ).is_err() {
                        auth_expired = true;
                        let _ = session
                            .text(json!({"type": "error", "error": "unauthorized"}).to_string())
                            .await;
                        break;
                    }
                    if crate::auth::require_active(&state, &user_id).await.is_err() {
                        auth_expired = true;
                        let _ = session
                            .text(json!({"type": "error", "error": "account_suspended"}).to_string())
                            .await;
                        break;
                    }
                    if session.text(json!({"type": "ping"}).to_string()).await.is_err() {
                        break;
                    }
                }
            }
        }

        let user_fully_offline = {
            let mut registry = state.ws_senders.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(entries) = registry.get_mut(&user_id) {
                entries.retain(|(id, _, _)| id != &conn_id);
                if entries.is_empty() {
                    registry.remove(&user_id);
                }
            }
            !registry.contains_key(&user_id)
        };
        // Presence: last socket closed -> notify conversation partners.
        if !analytics_only && user_fully_offline {
            let partners: Vec<String> = sqlx::query_scalar(
                "SELECT DISTINCT CASE WHEN user1_id = $1 THEN user2_id ELSE user1_id END \
                 FROM conversations WHERE user1_id = $1 OR user2_id = $1",
            )
            .bind(&user_id)
            .fetch_all(&state.db)
            .await
            .unwrap_or_default();
            for partner in partners {
                push_to_user(
                    &state,
                    &partner,
                    &json!({"type": "user_offline", "userId": user_id}).to_string(),
                );
            }
        }
        let close_reason = if auth_expired {
            Some(actix_ws::CloseReason {
                code: actix_ws::CloseCode::Other(4401),
                description: Some("unauthorized".to_string()),
            })
        } else {
            None
        };
        let _ = session.close(close_reason).await;
    });

    Ok(resp)
}

pub async fn chat(
    state: web::Data<AppState>,
    req: HttpRequest,
    stream: web::Payload,
) -> Result<HttpResponse, ApiError> {
    chat_socket(state, req, stream, false).await
}

pub async fn analytics_socket(
    state: web::Data<AppState>,
    req: HttpRequest,
    stream: web::Payload,
) -> Result<HttpResponse, ApiError> {
    chat_socket(state, req, stream, true).await
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/ws/chat", web::get().to(chat))
        .route("/v1/ws", web::get().to(chat))
        .route("/ws/chat", web::get().to(chat))
        .route("/api/v1/ws/analytics", web::get().to(analytics_socket));
}
