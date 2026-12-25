use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use serde_json::{json, Value};
use sqlx::PgPool;

pub fn decode_cursor_ms_id(cursor: &str) -> Option<(i64, String)> {
    let decoded = URL_SAFE_NO_PAD.decode(cursor).ok()?;
    let text = String::from_utf8(decoded).ok()?;
    let (ms, id) = text.split_once(':')?;
    Some((ms.parse().ok()?, id.to_string()))
}

/// Escapes a user term for use inside `ILIKE '%' || $1 || '%' ESCAPE '\'`.
pub fn escape_like_pattern(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for c in input.chars() {
        match c {
            '\\' | '%' | '_' => {
                out.push('\\');
                out.push(c);
            }
            _ => out.push(c),
        }
    }
    out
}

pub fn encode_cursor_ms_id(ms: i64, id: &str) -> String {
    URL_SAFE_NO_PAD.encode(format!("{ms}:{id}"))
}

pub async fn row_json(db: &PgPool, query: &str, id: &str) -> Option<Value> {
    sqlx::query_scalar::<_, Value>(query)
        .bind(id)
        .fetch_optional(db)
        .await
        .ok()
        .flatten()
}

pub fn merchant_json(row: &Value) -> Value {
    let mut user = row.clone();
    if let Some(obj) = user.as_object_mut() {
        obj.remove("password_hash");
        obj.remove("fcm_token");
        obj.remove("is_admin");
        if let Some(avatar) = obj.get("avatar_uri").cloned() {
            obj.insert("avatar_url".to_string(), avatar);
        }
        obj.entry("auth_provider".to_string())
            .or_insert_with(|| Value::String("local".to_string()));
    }
    user
}

pub async fn load_merchant_json(db: &PgPool, user_id: &str) -> Option<Value> {
    let row = row_json(
        db,
        "SELECT row_to_json(m) AS j FROM (SELECT * FROM merchants WHERE id = $1) m",
        user_id,
    )
    .await?;
    Some(merchant_json(&row))
}

pub fn token_response(access: &str, refresh: &str, user: &Value) -> Value {
    json!({
        "token": access,
        "access_token": access,
        "refresh_token": refresh,
        "user": user,
    })
}

pub fn refresh_response(access: &str, refresh: &str) -> Value {
    json!({
        "token": access,
        "access_token": access,
        "refresh_token": refresh,
    })
}
