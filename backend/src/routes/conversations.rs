use actix_web::{web, HttpResponse};
use chrono::Utc;
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{decode_cursor_ms_id, encode_cursor_ms_id};
use crate::state::AppState;

pub const MESSAGE_TYPES: [&str; 6] = ["text", "voice", "file", "product", "image", "location"];

#[derive(Debug, Clone, Default)]
pub struct OutgoingMessage {
    pub text: String,
    pub message_type: String,
    pub media_url: String,
    pub duration_seconds: i64,
    pub file_name: String,
    pub file_size: i64,
    pub mime_type: String,
    pub thumbnail_url: String,
    pub product: Option<Value>,
    pub location: Option<Value>,
    pub idempotency_key: String,
}

pub fn validate_outgoing(msg: &OutgoingMessage) -> ApiResult<()> {
    if msg.text.chars().count() > 2000 {
        return Err(bad_request("message_too_long"));
    }
    if msg.media_url.len() > 4096 {
        return Err(bad_request("media_url_too_long"));
    }
    if msg.file_size < 0 || msg.file_size > 16 * 1024 * 1024 {
        return Err(bad_request("file_too_large"));
    }
    if !msg.idempotency_key.is_empty() && msg.idempotency_key.len() > 128 {
        return Err(bad_request("invalid_idempotency_key"));
    }
    if !MESSAGE_TYPES.contains(&msg.message_type.as_str()) {
        return Err(bad_request("invalid_message_type"));
    }
    if msg.text.trim().is_empty()
        && msg.media_url.trim().is_empty()
        && msg.location.is_none()
        && msg.product.is_none()
    {
        return Err(bad_request("empty_message"));
    }
    if msg.message_type == "location" {
        let loc = msg.location.as_ref().ok_or_else(|| bad_request("invalid_location"))?;
        let lat = loc.get("lat").or_else(|| loc.get("latitude"));
        let lng = loc.get("lng").or_else(|| loc.get("longitude"));
        let label_ok = ["address", "name"]
            .iter()
            .any(|k| loc.get(*k).and_then(Value::as_str).map(|s| !s.is_empty()).unwrap_or(false));
        if lat.is_none() || lng.is_none() || !label_ok {
            return Err(bad_request("invalid_location"));
        }
    }
    if msg.message_type == "product" {
        if let Some(product) = &msg.product {
            if product.to_string().len() > 8192 {
                return Err(bad_request("invalid_message_type"));
            }
        }
    }
    Ok(())
}

pub fn message_json(row: &Value) -> Value {
    let mut out = row.clone();
    if let Some(obj) = out.as_object_mut() {
        let text = obj.get("message_text").cloned().unwrap_or_default();
        obj.insert("text".to_string(), text);
        let dup = |obj: &mut serde_json::Map<String, Value>, snake: &str, camel: &str| {
            if let Some(v) = obj.get(snake).cloned() {
                obj.insert(camel.to_string(), v);
            }
        };
        dup(obj, "conversation_id", "conversationId");
        dup(obj, "sender_id", "senderId");
        dup(obj, "message_type", "messageType");
        dup(obj, "media_url", "mediaUrl");
        dup(obj, "duration_seconds", "durationSeconds");
        dup(obj, "file_name", "fileName");
        dup(obj, "file_size", "fileSize");
        dup(obj, "mime_type", "mimeType");
        dup(obj, "thumbnail_url", "thumbnailUrl");
        dup(obj, "created_at", "createdAt");
        if obj.get("message_type").and_then(Value::as_str) == Some("location") {
            if let Some(text) = obj.get("text").and_then(Value::as_str).map(str::to_string) {
                if let Ok(parsed) = serde_json::from_str::<Value>(&text) {
                    if parsed.is_object() {
                        obj.insert("text".to_string(), Value::String(String::new()));
                        obj.insert("location".to_string(), parsed);
                    }
                }
            }
        }
        if let Some(product) = obj.get("product_json").cloned() {
            if let Some(text) = product.as_str() {
                if !text.is_empty() {
                    if let Ok(parsed) = serde_json::from_str::<Value>(text) {
                        obj.insert("product".to_string(), parsed);
                    }
                }
            }
            obj.remove("product_json");
        }
    }
    out
}

pub async fn persist_message(
    state: &AppState,
    conversation_id: &str,
    sender_id: &str,
    msg: &OutgoingMessage,
) -> ApiResult<(Value, i64, bool)> {
    validate_outgoing(msg)?;
    let mut tx = state.db.begin().await?;
    use sqlx::Row;
    let conv = sqlx::query(
        "SELECT user1_id, user2_id FROM conversations WHERE id = $1 FOR UPDATE",
    )
    .bind(conversation_id)
    .fetch_optional(&mut *tx)
    .await?;
    let Some(conv) = conv else {
        return Err(not_found("conversation_not_found"));
    };
    let user1: String = conv.try_get("user1_id")?;
    let user2: String = conv.try_get("user2_id")?;
    if sender_id != user1 && sender_id != user2 {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }

    if !msg.idempotency_key.is_empty() {
        let existing = sqlx::query_scalar::<_, Value>(
            "SELECT row_to_json(m) FROM (SELECT * FROM messages \
             WHERE conversation_id = $1 AND sender_id = $2 AND idempotency_key = $3) m",
        )
        .bind(conversation_id)
        .bind(sender_id)
        .bind(&msg.idempotency_key)
        .fetch_optional(&mut *tx)
        .await?;
        if let Some(row) = existing {
            tx.commit().await?;
            let seq = row.get("conversation_seq").and_then(Value::as_i64).unwrap_or(0);
            return Ok((message_json(&row), seq, true));
        }
    }

    let now_ms = Utc::now().timestamp_millis();
    let seq: i64 = sqlx::query_scalar(
        "UPDATE conversations SET last_seq = last_seq + 1, last_message = $2, \
         last_message_at = $3, updated_at = NOW() WHERE id = $1 RETURNING last_seq",
    )
    .bind(conversation_id)
    .bind(if msg.text.is_empty() {
        msg.message_type.clone()
    } else {
        msg.text.clone()
    })
    .bind(now_ms)
    .fetch_one(&mut *tx)
    .await?;

    let product_json = msg.product.as_ref().map(|p| p.to_string()).unwrap_or_default();
    let location_suffix = msg
        .location
        .as_ref()
        .map(|loc| serde_json::to_string(loc).unwrap_or_default())
        .filter(|s| !s.is_empty());
    let stored_text = match (&msg.text.is_empty(), &location_suffix) {
        (true, Some(loc)) => loc.clone(),
        _ => msg.text.clone(),
    };
    let message_id = Uuid::new_v4().to_string();
    sqlx::query(
        "INSERT INTO messages (id, conversation_id, sender_id, message_text, message_type, \
         media_url, timestamp, idempotency_key, conversation_seq, duration_seconds, file_name, \
         file_size, mime_type, thumbnail_url, product_json) \
         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15)",
    )
    .bind(&message_id)
    .bind(conversation_id)
    .bind(sender_id)
    .bind(&stored_text)
    .bind(&msg.message_type)
    .bind(&msg.media_url)
    .bind(now_ms)
    .bind(&msg.idempotency_key)
    .bind(seq)
    .bind(msg.duration_seconds)
    .bind(&msg.file_name)
    .bind(msg.file_size)
    .bind(&msg.mime_type)
    .bind(&msg.thumbnail_url)
    .bind(&product_json)
    .execute(&mut *tx)
    .await?;

    let row: Value = sqlx::query_scalar(
        "SELECT row_to_json(m) FROM (SELECT * FROM messages WHERE id = $1) m",
    )
    .bind(&message_id)
    .fetch_one(&mut *tx)
    .await?;
    tx.commit().await?;

    let recipient = if sender_id == user1 { user2.clone() } else { user1.clone() };
    let sender_name: String = sqlx::query_scalar("SELECT name FROM merchants WHERE id = $1")
        .bind(sender_id)
        .fetch_optional(&state.db)
        .await
        .ok()
        .flatten()
        .unwrap_or_default();
    let preview = if !msg.text.is_empty() {
        msg.text.chars().take(80).collect::<String>()
    } else if msg.location.is_some() {
        "📍 Location".to_string()
    } else if msg.media_url.is_empty() {
        msg.message_type.clone()
    } else {
        "📎 Media".to_string()
    };
    let push_title = if sender_name.is_empty() {
        "New message".to_string()
    } else {
        sender_name.clone()
    };
    let push_data = json!({
        "type": "chat",
        "title": push_title,
        "body": preview,
        "actor_name": push_title,
        "actor_id": sender_id,
        "conversation_id": conversation_id,
        "sender_id": sender_id,
    });
    let push_state = state.clone();
    tokio::spawn(async move {
        crate::push::send_to_user(&push_state, &recipient, &push_title, &preview, push_data).await;
    });

    Ok((message_json(&row), seq, false))
}

pub async fn other_party(state: &AppState, conversation_id: &str, user_id: &str) -> ApiResult<String> {
    let row: Option<(String, String)> = sqlx::query_as(
        "SELECT user1_id, user2_id FROM conversations WHERE id = $1",
    )
    .bind(conversation_id)
    .fetch_optional(&state.db)
    .await?;
    let (user1, user2) = row.ok_or_else(|| not_found("conversation_not_found"))?;
    if user_id == user1 {
        Ok(user2)
    } else if user_id == user2 {
        Ok(user1)
    } else {
        Err(ApiError::Forbidden("forbidden".to_string()))
    }
}

#[derive(Deserialize)]
pub struct ListParams {
    pub limit: Option<i64>,
    pub cursor: Option<String>,
}

pub async fn list(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<ListParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(100).clamp(1, 100);
    let cursor = params.cursor.as_deref().and_then(decode_cursor_ms_id);
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(c) FROM (\
         SELECT c.id, c.user1_id, c.user2_id, c.last_message, c.last_message_at, \
                c.last_seq, c.created_at, c.updated_at, \
                (SELECT COUNT(*) FROM messages m \
                 WHERE m.conversation_id = c.id AND m.sender_id <> $1 \
                   AND m.conversation_seq > COALESCE((SELECT r.last_read_seq FROM conversation_reads r \
                 WHERE r.conversation_id = c.id AND r.user_id = $1), 0)) AS unread_count, \
                CASE WHEN c.user1_id = $1 THEN c.user2_id ELSE c.user1_id END AS other_user_id, \
                o.name AS other_user_name, o.avatar_uri AS other_user_avatar \
         FROM conversations c JOIN merchants o \
           ON o.id = CASE WHEN c.user1_id = $1 THEN c.user2_id ELSE c.user1_id END \
         WHERE (c.user1_id = $1 OR c.user2_id = $1) \
           AND ($2::bigint IS NULL OR (c.last_message_at, c.id) < ($2, $3)) \
         ORDER BY c.last_message_at DESC, c.id DESC LIMIT $4) c",
    )
    .bind(&auth.id)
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
    let next_cursor_header: Option<String> = if has_more {
        items.last().and_then(|item| {
            let ms = item.get("last_message_at").and_then(Value::as_i64)?;
            let id = item.get("id").and_then(Value::as_str)?;
            Some(encode_cursor_ms_id(ms, id))
        })
    } else {
        None
    };
    let items: Vec<Value> = items
        .into_iter()
        .map(|row| {
            let get_str = |k: &str| row.get(k).and_then(Value::as_str).unwrap_or_default().to_string();
            let last_ms = row.get("last_message_at").and_then(Value::as_i64).unwrap_or(0);
            json!({
                "id": get_str("id"),
                "name": get_str("other_user_name"),
                "otherUserId": get_str("other_user_id"),
                "otherUserAvatar": get_str("other_user_avatar"),
                "otherUserOnline": false,
                "lastMessage": get_str("last_message"),
                "time": last_ms.to_string(),
                "unreadCount": row.get("unread_count").and_then(Value::as_i64).unwrap_or(0),
                "lastSeq": row.get("last_seq").and_then(Value::as_i64).unwrap_or(0),
            })
        })
        .collect();
    let mut response = HttpResponse::Ok();
    response.insert_header(("X-Has-More", if has_more { "1" } else { "0" }.to_string()));
    if let Some(cursor) = next_cursor_header {
        response.insert_header(("X-Next-Cursor", cursor));
    }
    Ok(response.json(items))
}

#[derive(Deserialize)]
pub struct MessagesParams {
    pub limit: Option<i64>,
    pub cursor: Option<String>,
    pub offset: Option<i64>,
}

pub async fn history(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    params: web::Query<MessagesParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let conversation_id = path.into_inner();
    let _ = other_party(&state, &conversation_id, &auth.id).await?;
    let limit = params.limit.unwrap_or(50).clamp(1, 100);

    let (rows_desc, has_more) = if let Some(cursor) = params.cursor.as_deref() {
        let (seq, _msg_id) =
            decode_cursor_ms_id(cursor).ok_or_else(|| bad_request("invalid_cursor"))?;
        let rows: Vec<Value> = sqlx::query_scalar(
            "SELECT row_to_json(m) FROM (SELECT * FROM messages \
             WHERE conversation_id = $1 AND conversation_seq < $2 \
             ORDER BY conversation_seq DESC LIMIT $3) m",
        )
        .bind(&conversation_id)
        .bind(seq)
        .bind(limit + 1)
        .fetch_all(&state.db)
        .await?;
        let has_more = rows.len() as i64 > limit;
        (rows, has_more)
    } else {
        let offset = params.offset.unwrap_or(0).clamp(0, 1000);
        let rows: Vec<Value> = sqlx::query_scalar(
            "SELECT row_to_json(m) FROM (SELECT * FROM messages \
             WHERE conversation_id = $1 ORDER BY conversation_seq DESC LIMIT $2 OFFSET $3) m",
        )
        .bind(&conversation_id)
        .bind(limit + 1)
        .bind(offset)
        .fetch_all(&state.db)
        .await?;
        let has_more = rows.len() as i64 > limit;
        (rows, has_more)
    };

    let mut items: Vec<Value> = rows_desc
        .into_iter()
        .take(limit as usize)
        .map(|row| message_json(&row))
        .collect();
    items.reverse();

    let mut body = json!({"hasMore": has_more, "messages": items});
    if has_more {
        if let Some(first) = body["messages"].as_array().and_then(|a| a.first()) {
            if let (Some(seq), Some(id)) = (
                first.get("conversation_seq").and_then(Value::as_i64),
                first.get("id").and_then(Value::as_str),
            ) {
                body["next_cursor"] = Value::String(encode_cursor_ms_id(seq, id));
            }
        }
    }
    Ok(HttpResponse::Ok().json(body))
}

#[derive(Deserialize)]
pub struct SendMessageRequest {
    pub text: Option<String>,
    pub message: Option<String>,
    pub message_type: Option<String>,
    #[serde(alias = "messageType")]
    pub message_type_camel: Option<String>,
    #[serde(alias = "type")]
    pub type_alias: Option<String>,
    pub media_url: Option<String>,
    #[serde(alias = "mediaUrl")]
    pub media_url_camel: Option<String>,
    pub duration_seconds: Option<i64>,
    #[serde(alias = "durationSeconds")]
    pub duration_seconds_camel: Option<i64>,
    pub file_name: Option<String>,
    #[serde(alias = "fileName")]
    pub file_name_camel: Option<String>,
    pub file_size: Option<i64>,
    #[serde(alias = "fileSize")]
    pub file_size_camel: Option<i64>,
    pub mime_type: Option<String>,
    #[serde(alias = "mimeType")]
    pub mime_type_camel: Option<String>,
    pub thumbnail_url: Option<String>,
    #[serde(alias = "thumbnailUrl")]
    pub thumbnail_url_camel: Option<String>,
    pub product: Option<Value>,
    pub location: Option<Value>,
    pub idempotency_key: Option<String>,
    #[serde(alias = "idempotencyKey")]
    pub idempotency_key_camel: Option<String>,
}

impl SendMessageRequest {
    pub fn to_outgoing(&self) -> OutgoingMessage {
        OutgoingMessage {
            text: self
                .text
                .clone()
                .or_else(|| self.message.clone())
                .unwrap_or_default(),
            message_type: self
                .message_type
                .clone()
                .or_else(|| self.message_type_camel.clone())
                .or_else(|| self.type_alias.clone())
                .unwrap_or_else(|| "text".to_string()),
            media_url: self
                .media_url
                .clone()
                .or_else(|| self.media_url_camel.clone())
                .unwrap_or_default(),
            duration_seconds: self.duration_seconds.or(self.duration_seconds_camel).unwrap_or(0),
            file_name: self
                .file_name
                .clone()
                .or_else(|| self.file_name_camel.clone())
                .unwrap_or_default(),
            file_size: self.file_size.or(self.file_size_camel).unwrap_or(0),
            mime_type: self
                .mime_type
                .clone()
                .or_else(|| self.mime_type_camel.clone())
                .unwrap_or_default(),
            thumbnail_url: self
                .thumbnail_url
                .clone()
                .or_else(|| self.thumbnail_url_camel.clone())
                .unwrap_or_default(),
            product: self.product.clone(),
            location: self.location.clone(),
            idempotency_key: self
                .idempotency_key
                .clone()
                .or_else(|| self.idempotency_key_camel.clone())
                .unwrap_or_default(),
        }
    }
}

pub async fn send_rest(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: web::Json<SendMessageRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let conversation_id = path.into_inner();
    let (message, seq, duplicate) =
        persist_message(&state, &conversation_id, &auth.id, &body.to_outgoing()).await?;
    if !duplicate {
        if let Ok(other) = other_party(&state, &conversation_id, &auth.id).await {
            let frame = json!({
                "type": "new_message",
                "conversation_id": conversation_id,
                "conversationId": conversation_id,
                "message": message,
            })
            .to_string();
            crate::routes::chat_ws::push_to_user(&state, &auth.id, &frame);
            crate::routes::chat_ws::push_to_user(&state, &other, &frame);
        }
    }
    Ok(HttpResponse::Ok().json(json!({
        "message": message,
        "id": message.get("id").cloned().unwrap_or(Value::Null),
        "createdAt": message.get("createdAt").cloned().unwrap_or(Value::Null),
        "conversation_seq": seq,
        "duplicate": duplicate,
    })))
}

#[derive(Deserialize)]
pub struct ReadParams {
    pub seq: Option<i64>,
}

pub async fn mark_read(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    params: web::Query<ReadParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let conversation_id = path.into_inner();
    let _ = other_party(&state, &conversation_id, &auth.id).await?;
    let seq = match params.seq {
        Some(seq) => seq,
        None => sqlx::query_scalar::<_, i64>("SELECT last_seq FROM conversations WHERE id = $1")
            .bind(&conversation_id)
            .fetch_one(&state.db)
            .await?,
    };
    sqlx::query(
        "INSERT INTO conversation_reads (conversation_id, user_id, last_read_seq) VALUES ($1,$2,$3) \
         ON CONFLICT (conversation_id, user_id) \
         DO UPDATE SET last_read_seq = GREATEST(conversation_reads.last_read_seq, EXCLUDED.last_read_seq), \
                       updated_at = NOW()",
    )
    .bind(&conversation_id)
    .bind(&auth.id)
    .bind(seq)
    .execute(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({"ok": true})))
}

pub async fn get_or_create(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let other_id = path.into_inner();
    if other_id == auth.id {
        return Err(bad_request("invalid_id"));
    }
    let exists: bool = sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM merchants WHERE id = $1)")
        .bind(&other_id)
        .fetch_one(&state.db)
        .await?;
    if !exists {
        return Err(not_found("user_not_found"));
    }
    let (user1, user2) = if auth.id < other_id {
        (auth.id.clone(), other_id.clone())
    } else {
        (other_id.clone(), auth.id.clone())
    };
    sqlx::query(
        "INSERT INTO conversations (id, user1_id, user2_id) VALUES ($1,$2,$3) \
         ON CONFLICT (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id)) DO NOTHING",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(&user1)
    .bind(&user2)
    .execute(&state.db)
    .await?;
    let (conversation_id, other_name, other_avatar): (String, String, String) = sqlx::query_as(
        "SELECT c.id, o.name, COALESCE(o.avatar_uri, '') \
         FROM conversations c JOIN merchants o ON o.id = $3 \
         WHERE c.user1_id = $1 AND c.user2_id = $2",
    )
    .bind(&user1)
    .bind(&user2)
    .bind(&other_id)
    .fetch_one(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({
        "conversationId": conversation_id,
        "id": conversation_id,
        "otherUserId": other_id,
        "otherUserName": other_name,
        "name": other_name,
        "otherUserAvatar": other_avatar,
        "otherUserOnline": false,
    })))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/conversations", web::get().to(list))
        .route("/api/v1/conversations/{id}/messages", web::get().to(history))
        .route("/api/v1/conversations/{id}/messages", web::post().to(send_rest))
        .route("/api/v1/conversations/{id}/read", web::post().to(mark_read))
        .route("/api/v1/conversations/{userId}", web::post().to(get_or_create));
}
