use std::time::{Duration, Instant};

use serde_json::{json, Value};

use crate::state::{AppState, FcmServiceAccount};

async fn load_service_account(state: &AppState) -> Option<FcmServiceAccount> {
    {
        let cached = state.fcm_sa.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(sa) = &*cached {
            return Some(sa.clone());
        }
    }
    let text = tokio::fs::read_to_string(&state.cfg.fcm_service_account_path)
        .await
        .ok()?;
    let v: Value = serde_json::from_str(&text).ok()?;
    let sa = FcmServiceAccount {
        project_id: v.get("project_id")?.as_str()?.to_string(),
        client_email: v.get("client_email")?.as_str()?.to_string(),
        private_key: v.get("private_key")?.as_str()?.to_string(),
    };
    let mut cached = state.fcm_sa.lock().unwrap_or_else(|e| e.into_inner());
    *cached = Some(sa.clone());
    Some(sa)
}

async fn access_token(state: &AppState, sa: &FcmServiceAccount) -> Option<String> {
    {
        let cached = state.fcm_token.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((token, expires_at)) = &*cached {
            if Instant::now() < *expires_at {
                return Some(token.clone());
            }
        }
    }
    let now = chrono::Utc::now().timestamp();
    let claims = json!({
        "iss": sa.client_email,
        "sub": sa.client_email,
        "aud": "https://oauth2.googleapis.com/token",
        "scope": "https://www.googleapis.com/auth/firebase.messaging",
        "iat": now,
        "exp": now + 3600,
    });
    let jwt = jsonwebtoken::encode(
        &jsonwebtoken::Header::new(jsonwebtoken::Algorithm::RS256),
        &claims,
        &jsonwebtoken::EncodingKey::from_rsa_pem(sa.private_key.as_bytes()).ok()?,
    )
    .ok()?;
    let resp: Value = state
        .http
        .post("https://oauth2.googleapis.com/token")
        .form(&[
            ("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer"),
            ("assertion", &jwt),
        ])
        .send()
        .await
        .ok()?
        .json()
        .await
        .ok()?;
    let token = resp.get("access_token")?.as_str()?.to_string();
    let expires_in = resp.get("expires_in").and_then(Value::as_u64).unwrap_or(3000);
    let mut cached = state.fcm_token.lock().unwrap_or_else(|e| e.into_inner());
    *cached = Some((
        token.clone(),
        Instant::now() + Duration::from_secs(expires_in.saturating_sub(60).max(60)),
    ));
    Some(token)
}

/// Send an FCM notification (HTTP v1) to all registered devices of a user.
/// No-op when the service-account file is missing/unreadable.
pub async fn send_to_user(state: &AppState, user_id: &str, title: &str, body: &str, data: Value) {
    let Some(sa) = load_service_account(state).await else {
        return;
    };
    let Some(token) = access_token(state, &sa).await else {
        log::warn!("fcm: could not obtain access token");
        return;
    };
    let tokens: Vec<String> = sqlx::query_scalar(
        "SELECT token FROM push_tokens WHERE user_id = $1 ORDER BY last_seen_at DESC LIMIT 5",
    )
    .bind(user_id)
    .fetch_all(&state.db)
    .await
    .unwrap_or_default();
    let mut data_str = serde_json::Map::new();
    if let Value::Object(map) = &data {
        for (k, v) in map {
            data_str.insert(
                k.clone(),
                Value::String(match v {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                }),
            );
        }
    }
    data_str
        .entry("title".to_string())
        .or_insert_with(|| Value::String(title.to_string()));
    data_str
        .entry("body".to_string())
        .or_insert_with(|| Value::String(body.to_string()));
    for device_token in tokens {
        // Data-only high-priority payload so Android always invokes
        // MyFirebaseMessagingService.onMessageReceived() even when the app
        // is killed (required for WhatsApp-style call full-screen intents,
        // per-type channels, and local persistence).
        let payload = json!({
            "message": {
                "token": &device_token,
                "data": data_str,
                "android": {
                    "priority": "high",
                    "ttl": "60s",
                },
            }
        });
        let url = format!(
            "https://fcm.googleapis.com/v1/projects/{}/messages:send",
            sa.project_id
        );
        match state.http.post(&url).bearer_auth(&token).json(&payload).send().await {
            Ok(resp) => {
                let status = resp.status();
                if !status.is_success() {
                    let body = resp.text().await.unwrap_or_default();
                    log::warn!(
                        "fcm send failed: status={} body={}",
                        status,
                        &body.chars().take(300).collect::<String>()
                    );
                    if body.contains("UNREGISTERED") {
                        let _ = sqlx::query("DELETE FROM push_tokens WHERE token = $1")
                            .bind(&device_token)
                            .execute(&state.db)
                            .await;
                    }
                }
            }
            Err(err) => log::warn!("fcm send error: {err}"),
        }
    }
}
