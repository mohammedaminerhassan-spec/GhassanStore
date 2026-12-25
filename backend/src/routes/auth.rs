use actix_web::{web, HttpRequest, HttpResponse};
use chrono::Utc;
use rand::Rng;
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{
    check_rate_limit, decode_refresh_token, hash_password_async,
    issue_token_pair, issue_token_pair_exec, require_active, sha256_hex, verify_password_async, AuthUser,
};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{load_merchant_json, refresh_response, token_response};
use crate::routes::client_ip;
use crate::state::AppState;

#[derive(Deserialize)]
pub struct LoginRequest {
    pub email: Option<String>,
    pub identifier: Option<String>,
    pub phone: Option<String>,
    pub password: String,
}

#[derive(Deserialize)]
pub struct RegisterRequest {
    pub email: String,
    pub name: String,
    pub phone: Option<String>,
    pub password: String,
}

#[derive(Deserialize)]
pub struct SocialLoginRequest {
    pub id_token: Option<String>,
    #[serde(alias = "idToken")]
    pub id_token_camel: Option<String>,
    pub access_token: Option<String>,
    #[serde(alias = "accessToken")]
    pub access_token_camel: Option<String>,
    pub token: Option<String>,
}

impl SocialLoginRequest {
    fn token(&self) -> Option<&str> {
        self.id_token
            .as_deref()
            .or(self.id_token_camel.as_deref())
            .or(self.access_token.as_deref())
            .or(self.access_token_camel.as_deref())
            .or(self.token.as_deref())
    }
}

#[derive(Deserialize)]
pub struct RefreshRequest {
    pub refresh_token: Option<String>,
    #[serde(alias = "refreshToken")]
    pub refresh_token_camel: Option<String>,
}

impl RefreshRequest {
    fn token(&self) -> Option<&str> {
        self.refresh_token.as_deref().or(self.refresh_token_camel.as_deref())
    }
}

#[derive(Deserialize)]
pub struct CodeRequest {
    pub email: Option<String>,
    pub identifier: Option<String>,
    pub code: String,
}

#[derive(Deserialize)]
pub struct ResetPasswordRequest {
    pub email: Option<String>,
    pub identifier: Option<String>,
    pub code: String,
    #[serde(alias = "newPassword")]
    pub new_password: String,
}

#[derive(Deserialize)]
pub struct ProfileUpdate {
    pub name: Option<String>,
    pub phone: Option<String>,
    pub avatar_uri: Option<String>,
    #[serde(alias = "avatarUri", alias = "avatar_url", alias = "avatarUrl")]
    pub avatar_uri_alias: Option<String>,
    pub cover_uri: Option<String>,
    #[serde(alias = "coverUri", alias = "cover_url", alias = "coverUrl")]
    pub cover_uri_alias: Option<String>,
    pub store_description: Option<String>,
    #[serde(alias = "storeDescription")]
    pub store_description_camel: Option<String>,
    pub store_address: Option<String>,
    #[serde(alias = "storeAddress")]
    pub store_address_camel: Option<String>,
    pub store_response_time: Option<String>,
    #[serde(alias = "storeResponseTime")]
    pub store_response_time_camel: Option<String>,
    pub store_payment_info: Option<String>,
    #[serde(alias = "storePaymentInfo")]
    pub store_payment_info_camel: Option<String>,
}

fn first_non_empty<'a>(a: Option<&'a str>, b: Option<&'a str>) -> Option<&'a str> {
    a.or(b).filter(|v| !v.is_empty())
}

/// Mirrors the `phone_normalized` generated column (migration 001) so login
/// and email checks accept 06…, 00212…, 212… and +212… interchangeably.
fn normalize_phone_for_lookup(raw: &str) -> String {
    let p: String = raw
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-' && *c != '(' && *c != ')')
        .collect();
    if p.is_empty() || p.starts_with('+') {
        return p;
    }
    if let Some(rest) = p.strip_prefix("00212") {
        return format!("+212{rest}");
    }
    if p.starts_with("212") && (12..=13).contains(&p.len()) {
        return format!("+{p}");
    }
    if (p.starts_with("06") || p.starts_with("07")) && p.len() == 10 {
        return format!("+212{}", &p[1..]);
    }
    if p.len() == 9 && (p.starts_with('6') || p.starts_with('7')) {
        return format!("+212{p}");
    }
    p
}

/// Sends via Resend. Returns false (and logs, without the body/code) when the
/// provider rejects the request or the API key is not configured.
async fn send_email(state: &AppState, to: &str, subject: &str, text: &str) -> bool {
    let Some(api_key) = state.cfg.resend_api_key.as_deref().filter(|v| !v.is_empty()) else {
        log::warn!("email to {to}: {subject} (RESEND_API_KEY unset, skipped)");
        return false;
    };
    let result = state
        .http
        .post("https://api.resend.com/emails")
        .bearer_auth(api_key)
        .json(&json!({
            "from": state.cfg.resend_from_email,
            "to": [to],
            "subject": subject,
            "text": text,
        }))
        .send()
        .await;
    match result {
        Ok(resp) if resp.status().is_success() => true,
        Ok(resp) => {
            let status = resp.status();
            let body = resp.text().await.unwrap_or_default();
            log::warn!(
                "resend email failed status={status} to={to} body={}",
                body.chars().take(300).collect::<String>()
            );
            false
        }
        Err(err) => {
            log::warn!("resend email failed to={to}: {err}");
            false
        }
    }
}

/// Resolves an email-or-phone identifier to (user_id, email).
async fn resolve_user_by_identifier(state: &AppState, identifier: &str) -> Option<(String, String)> {
    let raw = identifier.trim();
    if raw.is_empty() {
        return None;
    }
    let normalized = normalize_phone_for_lookup(raw);
    sqlx::query_as::<_, (String, String)>(
        "SELECT id, email FROM merchants \
         WHERE lower(email) = lower($1) OR phone = $1 OR phone_normalized = $2 \
         ORDER BY (lower(email) = lower($1)) DESC LIMIT 1",
    )
    .bind(raw)
    .bind(&normalized)
    .fetch_optional(&state.db)
    .await
    .ok()
    .flatten()
}

fn generate_code() -> String {
    format!("{:06}", rand::thread_rng().gen_range(0..1_000_000))
}

async fn find_or_create_social(
    state: &AppState,
    provider: &str,
    subject: &str,
    email: Option<&str>,
    email_verified: bool,
    name: Option<&str>,
    avatar: Option<&str>,
) -> ApiResult<Value> {
    let existing: Option<String> = sqlx::query_scalar(
        "SELECT user_id FROM auth_identities WHERE provider = $1 AND provider_subject = $2",
    )
    .bind(provider)
    .bind(subject)
    .fetch_optional(&state.db)
    .await?;
    if let Some(user_id) = existing {
        return load_merchant_json(&state.db, &user_id)
            .await
            .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("identity without merchant")));
    }

    let email_value = email
        .map(|e| e.to_string())
        .unwrap_or_else(|| format!("{subject}@{provider}.invalid"));
    let by_email: Option<String> = if email_verified {
        sqlx::query_scalar("SELECT id FROM merchants WHERE lower(email) = lower($1)")
            .bind(&email_value)
            .fetch_optional(&state.db)
            .await?
    } else {
        None
    };
    let user_id = match by_email {
        Some(id) => id,
        None => {
            let new_id = Uuid::new_v4().to_string();
            let display_name = name
                .filter(|n| !n.is_empty())
                .map(|n| n.to_string())
                .unwrap_or_else(|| email_value.split('@').next().unwrap_or("user").to_string());
            sqlx::query(
                "INSERT INTO merchants (id, name, phone, email, avatar_uri, is_google_account) \
                 VALUES ($1,$2,'',$3,$4,$5)",
            )
            .bind(&new_id)
            .bind(display_name)
            .bind(&email_value)
            .bind(avatar.unwrap_or_default())
            .bind(provider == "google")
            .execute(&state.db)
            .await?;
            new_id
        }
    };
    sqlx::query(
        "INSERT INTO auth_identities (user_id, provider, provider_subject, email) \
         VALUES ($1,$2,$3,$4) ON CONFLICT (provider, lower(provider_subject)) DO NOTHING",
    )
    .bind(&user_id)
    .bind(provider)
    .bind(subject)
    .bind(email)
    .execute(&state.db)
    .await?;
    load_merchant_json(&state.db, &user_id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("merchant not found after create")))
}

async fn finish_login(state: &AppState, user: &Value) -> ApiResult<HttpResponse> {
    let user_id = user.get("id").and_then(Value::as_str).unwrap_or_default();
    let email = user.get("email").and_then(Value::as_str).unwrap_or_default();
    if user.get("is_banned").and_then(Value::as_bool).unwrap_or(false) {
        return Err(ApiError::Forbidden("account_suspended".to_string()));
    }
    let pair = issue_token_pair(state, user_id, email, None).await?;
    Ok(HttpResponse::Ok().json(token_response(&pair.access_token, &pair.refresh_token, user)))
}

pub async fn register(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<RegisterRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "register", &client_ip(&req), 5, 300).await?;
    let email = body.email.trim().to_lowercase();
    if body.name.trim().is_empty() {
        return Err(bad_request("invalid_name"));
    }
    let email_valid = {
        let parts: Vec<&str> = email.split('@').collect();
        parts.len() == 2
            && !parts[0].is_empty()
            && parts[1].contains('.')
            && !email.chars().any(|c| c.is_whitespace())
    };
    if !email_valid {
        return Err(bad_request("invalid_email"));
    }
    if body.password.len() < 8 {
        return Err(bad_request("password_too_short"));
    }
    let existing: Option<String> =
        sqlx::query_scalar("SELECT id FROM merchants WHERE lower(email) = $1")
            .bind(&email)
            .fetch_optional(&state.db)
            .await?;
    if existing.is_some() {
        return Err(ApiError::Conflict("account_exists".to_string()));
    }
    let user_id = Uuid::new_v4().to_string();
    let password_hash = hash_password_async(body.password.clone()).await?;
    let phone = body.phone.as_deref().unwrap_or_default().trim();
    let insert = sqlx::query(
        "INSERT INTO merchants (id, name, phone, email, password_hash) VALUES ($1,$2,$3,$4,$5)",
    )
    .bind(&user_id)
    .bind(body.name.trim())
    .bind(phone)
    .bind(&email)
    .bind(&password_hash)
    .execute(&state.db)
    .await;
    match insert {
        Ok(_) => {}
        Err(sqlx::Error::Database(ref db_err)) if db_err.is_unique_violation() => {
            return Err(ApiError::Conflict("account_exists".to_string()));
        }
        Err(err) => return Err(err.into()),
    }
    sqlx::query(
        "INSERT INTO auth_identities (user_id, provider, provider_subject, email) \
         VALUES ($1,'email',$2,$2)",
    )
    .bind(&user_id)
    .bind(&email)
    .execute(&state.db)
    .await?;
    if let Ok(code) = issue_code(&state, "email_verification_tokens", &email, &user_id).await {
        send_email(
            &state,
            &email,
            "Your GhassanStore verification code",
            &format!("Your verification code is: {code}\nIt expires in 15 minutes."),
        )
        .await;
    }
    let user = load_merchant_json(&state.db, &user_id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("user vanished")))?;
    finish_login(&state, &user).await
}

pub async fn login(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<LoginRequest>,
) -> ApiResult<HttpResponse> {
    let identifier = body
        .identifier
        .as_deref()
        .or(body.email.as_deref())
        .or(body.phone.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    check_rate_limit(&state, "login", &format!("{}:{identifier}", client_ip(&req)), 10, 300).await?;
    let normalized_phone = normalize_phone_for_lookup(&identifier);
    let row = sqlx::query(
        "SELECT id, password_hash, is_banned FROM merchants \
         WHERE lower(email) = lower($1) OR phone = $1 OR phone_normalized = $2 \
         ORDER BY (lower(email) = lower($1)) DESC, (phone_normalized = $2) DESC LIMIT 1",
    )
    .bind(&identifier)
    .bind(&normalized_phone)
    .fetch_optional(&state.db)
    .await?;
    let Some(row) = row else {
        // Dummy Argon2 work so unknown identifiers cost the same time as real
        // password checks (no user-enumeration timing signal).
        let _ = hash_password_async(Uuid::new_v4().to_string()).await;
        return Err(ApiError::Unauthorized);
    };
    use sqlx::Row;
    let stored_hash: Option<String> = row.try_get("password_hash").unwrap_or(None);
    let Some(stored_hash) = stored_hash else {
        let _ = hash_password_async(Uuid::new_v4().to_string()).await;
        return Err(ApiError::Unauthorized);
    };
    if !verify_password_async(body.password.clone(), stored_hash.clone()).await {
        return Err(ApiError::Unauthorized);
    }
    let user_id: String = row.try_get("id").map_err(|_| ApiError::Unauthorized)?;
    if row.try_get::<bool, _>("is_banned").unwrap_or(false) {
        return Err(ApiError::Forbidden("account_suspended".to_string()));
    }
    let user = load_merchant_json(&state.db, &user_id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("user vanished")))?;
    finish_login(&state, &user).await
}

async fn social_login(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<SocialLoginRequest>,
    provider: &str,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "provider", &client_ip(&req), 10, 300).await?;
    let token = body.token().ok_or_else(|| bad_request("invalid_token"))?;
    let (subject, email, email_verified, name, avatar): (String, Option<String>, bool, Option<String>, Option<String>) =
        match provider {
            "google" => {
                let expected_aud = state
                    .cfg
                    .google_client_id
                    .as_deref()
                    .ok_or_else(|| ApiError::NotImplemented("google_not_configured".to_string()))?;
                let resp: Value = state
                    .http
                    .get("https://oauth2.googleapis.com/tokeninfo")
                    .query(&[("id_token", token)])
                    .send()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?
                    .json()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?;
                if resp.get("aud").and_then(Value::as_str) != Some(expected_aud) {
                    return Err(ApiError::Unauthorized);
                }
                let email_verified = matches!(
                    resp.get("email_verified"),
                    Some(Value::Bool(true)) | Some(Value::String(_))
                ) && match resp.get("email_verified") {
                    Some(Value::Bool(b)) => *b,
                    Some(Value::String(s)) => s.eq_ignore_ascii_case("true"),
                    _ => false,
                };
                let subject = resp
                    .get("sub")
                    .and_then(Value::as_str)
                    .ok_or(ApiError::Unauthorized)?
                    .to_string();
                (
                    subject,
                    resp.get("email").and_then(Value::as_str).map(str::to_string),
                    email_verified,
                    resp.get("name").and_then(Value::as_str).map(str::to_string),
                    resp.get("picture").and_then(Value::as_str).map(str::to_string),
                )
            }
            "facebook" => {
                let app_id = state
                    .cfg
                    .facebook_app_id
                    .as_deref()
                    .ok_or_else(|| ApiError::NotImplemented("facebook_not_configured".to_string()))?;
                let app_secret = state
                    .cfg
                    .facebook_app_secret
                    .as_deref()
                    .ok_or_else(|| ApiError::NotImplemented("facebook_not_configured".to_string()))?;
                let app_token = format!("{app_id}|{app_secret}");
                let debug_resp: Value = state
                    .http
                    .get("https://graph.facebook.com/debug_token")
                    .query(&[
                        ("input_token", token),
                        ("access_token", app_token.as_str()),
                    ])
                    .send()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?
                    .json()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?;
                let data = debug_resp.get("data").ok_or(ApiError::Unauthorized)?;
                let is_valid = data.get("is_valid").and_then(Value::as_bool).unwrap_or(false);
                let token_app_id = data.get("app_id").and_then(Value::as_str).unwrap_or_default();
                if !is_valid || token_app_id != app_id {
                    return Err(ApiError::Unauthorized);
                }
                let resp: Value = state
                    .http
                    .get("https://graph.facebook.com/me")
                    .query(&[
                        ("access_token", token),
                        ("fields", "id,name,email,picture"),
                    ])
                    .send()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?
                    .json()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?;
                let subject = resp
                    .get("id")
                    .and_then(Value::as_str)
                    .ok_or(ApiError::Unauthorized)?
                    .to_string();
                let picture = resp
                    .get("picture")
                    .and_then(|p| p.get("data"))
                    .and_then(|d| d.get("url"))
                    .and_then(Value::as_str)
                    .map(str::to_string);
                (
                    subject,
                    resp.get("email").and_then(Value::as_str).map(str::to_string),
                    false,
                    resp.get("name").and_then(Value::as_str).map(str::to_string),
                    picture,
                )
            }
            _ => {
                let api_key = state
                    .cfg
                    .firebase_api_key
                    .clone()
                    .ok_or_else(|| ApiError::NotImplemented("firebase_not_configured".to_string()))?;
                let resp: Value = state
                    .http
                    .post("https://identitytoolkit.googleapis.com/v1/accounts:lookup")
                    .query(&[("key", api_key.as_str())])
                    .json(&json!({"idToken": token}))
                    .send()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?
                    .json()
                    .await
                    .map_err(|_| ApiError::Unauthorized)?;
                let user = resp
                    .get("users")
                    .and_then(Value::as_array)
                    .and_then(|users| users.first())
                    .ok_or(ApiError::Unauthorized)?;
                (
                    user.get("localId")
                        .and_then(Value::as_str)
                        .ok_or(ApiError::Unauthorized)?
                        .to_string(),
                    user.get("email").and_then(Value::as_str).map(str::to_string),
                    user.get("emailVerified").and_then(Value::as_bool).unwrap_or(false),
                    user.get("displayName")
                        .and_then(Value::as_str)
                        .map(str::to_string),
                    user.get("photoUrl")
                        .and_then(Value::as_str)
                        .map(str::to_string),
                )
            }
        };
    let user = find_or_create_social(&state, provider, &subject, email.as_deref(), email_verified, name.as_deref(), avatar.as_deref()).await?;
    finish_login(&state, &user).await
}

pub async fn google_login(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<SocialLoginRequest>,
) -> ApiResult<HttpResponse> {
    social_login(state, req, body, "google").await
}

pub async fn facebook_login(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<SocialLoginRequest>,
) -> ApiResult<HttpResponse> {
    social_login(state, req, body, "facebook").await
}

pub async fn firebase_login(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<SocialLoginRequest>,
) -> ApiResult<HttpResponse> {
    social_login(state, req, body, "firebase").await
}

pub async fn refresh(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<RefreshRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "refresh", &client_ip(&req), 30, 300).await?;
    let token = body.token().ok_or_else(|| bad_request("refresh_token_required"))?;
    let (user_id, _jti) = decode_refresh_token(
        &state.cfg.jwt_secret,
        &state.cfg.jwt_issuer,
        &state.cfg.jwt_audience,
        token,
    )?;
    let token_hash = sha256_hex(token);
    let invalid = || ApiError::Unauthorized;

    let mut tx = state.db.begin().await?;
    use sqlx::Row;
    let row = sqlx::query(
        "SELECT family_id, expires_at, user_id FROM refresh_tokens \
         WHERE token_hash = $1 FOR UPDATE",
    )
    .bind(&token_hash)
    .fetch_optional(&mut *tx)
    .await?;

    let Some(row) = row else {
        let tombstone: Option<(String, chrono::DateTime<Utc>, Option<String>)> = sqlx::query_as(
            "SELECT user_id, consumed_at, family_id FROM refresh_token_reuse WHERE token_hash = $1",
        )
        .bind(&token_hash)
        .fetch_optional(&mut *tx)
        .await?;
        return match tombstone {
            Some((_, _, family)) => {
                if let Some(family) = family {
                    let _ = sqlx::query("DELETE FROM refresh_tokens WHERE family_id = $1")
                        .bind(family)
                        .execute(&mut *tx)
                        .await;
                }
                Err(invalid())
            }
            None => Err(invalid()),
        };
    };

    let family_id: Option<String> = row.try_get("family_id").ok().flatten();
    let expires_at: chrono::DateTime<Utc> = row.try_get("expires_at")?;
    let owner: String = row.try_get("user_id")?;
    if owner != user_id || expires_at <= Utc::now() {
        return Err(invalid());
    }

    let email: String = sqlx::query_scalar("SELECT email FROM merchants WHERE id = $1")
        .bind(&user_id)
        .fetch_optional(&mut *tx)
        .await?
        .unwrap_or_default();

    let pair = issue_token_pair_exec(&mut *tx, &state.cfg, &user_id, &email, family_id.as_deref()).await?;
    sqlx::query("DELETE FROM refresh_tokens WHERE token_hash = $1")
        .bind(&token_hash)
        .execute(&mut *tx)
        .await?;
    sqlx::query(
        "INSERT INTO refresh_token_reuse (token_hash, user_id, family_id) VALUES ($1,$2,$3) \
         ON CONFLICT (token_hash) DO NOTHING",
    )
    .bind(&token_hash)
    .bind(&user_id)
    .bind(&family_id)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(HttpResponse::Ok().json(refresh_response(&pair.access_token, &pair.refresh_token)))
}

#[derive(Deserialize)]
pub struct LogoutRequest {
    pub refresh_token: Option<String>,
    #[serde(alias = "refreshToken")]
    pub refresh_token_camel: Option<String>,
    pub push_token: Option<String>,
    pub token: Option<String>,
    pub fcm_token: Option<String>,
}

pub async fn logout(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<LogoutRequest>,
) -> ApiResult<HttpResponse> {
    if let Some(refresh) = body.refresh_token.as_deref().or(body.refresh_token_camel.as_deref()) {
        let _ = sqlx::query("DELETE FROM refresh_tokens WHERE token_hash = $1")
            .bind(sha256_hex(refresh))
            .execute(&state.db)
            .await;
    }
    if let Some(user_id) = crate::routes::optional_user_id(&req, &state) {
        if let Some(push) = body
            .push_token
            .as_deref()
            .or(body.token.as_deref())
            .or(body.fcm_token.as_deref())
        {
            let _ = sqlx::query("DELETE FROM push_tokens WHERE user_id = $1 AND token = $2")
                .bind(&user_id)
                .bind(push)
                .execute(&state.db)
                .await;
        }
    }
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn me(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let user = load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| not_found("user_not_found"))?;
    if user.get("is_banned").and_then(Value::as_bool).unwrap_or(false) {
        return Ok(HttpResponse::Forbidden().json(json!({
            "error": "account_suspended",
            "user": user,
        })));
    }
    Ok(HttpResponse::Ok().json(json!({"user": user})))
}

#[derive(Deserialize)]
pub struct ProfessionalModeBody {
    pub store_name: Option<String>,
    #[serde(alias = "storeName")]
    pub store_name_camel: Option<String>,
    pub store_description: Option<String>,
    #[serde(alias = "storeDescription")]
    pub store_description_camel: Option<String>,
    pub store_address: Option<String>,
    #[serde(alias = "storeAddress")]
    pub store_address_camel: Option<String>,
    pub avatar_uri: Option<String>,
    #[serde(alias = "avatarUri")]
    pub avatar_uri_camel: Option<String>,
    pub cover_uri: Option<String>,
    #[serde(alias = "coverUri")]
    pub cover_uri_camel: Option<String>,
}

pub async fn professional_mode(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: Option<web::Json<ProfessionalModeBody>>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    if let Some(body) = body.as_ref() {
        if let Some(name) = first_non_empty(
            body.store_name.as_deref(),
            body.store_name_camel.as_deref(),
        ) {
            if name.trim().chars().count() < 2 {
                return Err(bad_request("invalid_store_name"));
            }
        }
    }
    let empty = ProfessionalModeBody {
        store_name: None,
        store_name_camel: None,
        store_description: None,
        store_description_camel: None,
        store_address: None,
        store_address_camel: None,
        avatar_uri: None,
        avatar_uri_camel: None,
        cover_uri: None,
        cover_uri_camel: None,
    };
    let body = body.map(|j| j.into_inner()).unwrap_or(empty);
    let mut builder =
        sqlx::QueryBuilder::new("UPDATE merchants SET account_type = 'professional'");
    let push_str = |builder: &mut sqlx::QueryBuilder<sqlx::Postgres>,
                    column: &str,
                    value: &Option<String>| {
        if let Some(v) = value {
            builder.push(format!(", {column} = "));
            builder.push_bind(v.clone());
        }
    };
    push_str(
        &mut builder,
        "name",
        &first_non_empty(body.store_name.as_deref(), body.store_name_camel.as_deref())
            .map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_description",
        &first_non_empty(
            body.store_description.as_deref(),
            body.store_description_camel.as_deref(),
        )
        .map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_address",
        &first_non_empty(body.store_address.as_deref(), body.store_address_camel.as_deref())
            .map(str::to_string),
    );
    push_str(
        &mut builder,
        "avatar_uri",
        &first_non_empty(body.avatar_uri.as_deref(), body.avatar_uri_camel.as_deref())
            .map(str::to_string),
    );
    push_str(
        &mut builder,
        "cover_uri",
        &first_non_empty(body.cover_uri.as_deref(), body.cover_uri_camel.as_deref())
            .map(str::to_string),
    );
    builder.push(" WHERE id = ");
    builder.push_bind(&auth.id);
    builder.build().execute(&state.db).await?;
    let user = load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("user vanished")))?;
    Ok(HttpResponse::Ok().json(json!({"ok": true, "user": user})))
}

pub async fn deactivate_professional_mode(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    sqlx::query("UPDATE merchants SET account_type = 'personal' WHERE id = $1")
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    let user = load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("user vanished")))?;
    Ok(HttpResponse::Ok().json(json!({"ok": true, "user": user})))
}

pub async fn update_profile(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<ProfileUpdate>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let mut builder = sqlx::QueryBuilder::new("UPDATE merchants SET ");
    let mut first = true;
    let mut push_str = |builder: &mut sqlx::QueryBuilder<sqlx::Postgres>,
                    column: &str,
                    value: &Option<String>| {
        // Empty strings mean "no change" — never wipe stored fields with "".
        if let Some(v) = value.as_ref().filter(|v| !v.trim().is_empty()) {
            if !first {
                builder.push(", ");
            }
            first = false;
            builder.push(format!("{column} = "));
            builder.push_bind(v.clone());
        }
    };
    push_str(&mut builder, "name", &body.name);
    push_str(&mut builder, "phone", &body.phone);
    push_str(
        &mut builder,
        "avatar_uri",
        &first_non_empty(body.avatar_uri.as_deref(), body.avatar_uri_alias.as_deref()).map(str::to_string),
    );
    push_str(
        &mut builder,
        "cover_uri",
        &first_non_empty(body.cover_uri.as_deref(), body.cover_uri_alias.as_deref()).map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_description",
        &first_non_empty(
            body.store_description.as_deref(),
            body.store_description_camel.as_deref(),
        )
        .map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_address",
        &first_non_empty(body.store_address.as_deref(), body.store_address_camel.as_deref())
            .map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_response_time",
        &first_non_empty(
            body.store_response_time.as_deref(),
            body.store_response_time_camel.as_deref(),
        )
        .map(str::to_string),
    );
    push_str(
        &mut builder,
        "store_payment_info",
        &first_non_empty(
            body.store_payment_info.as_deref(),
            body.store_payment_info_camel.as_deref(),
        )
        .map(str::to_string),
    );
    if first {
        let user = load_merchant_json(&state.db, &auth.id)
            .await
            .ok_or_else(|| not_found("user_not_found"))?;
        return Ok(HttpResponse::Ok().json(json!({"user": user})));
    }
    builder.push(" WHERE id = ");
    builder.push_bind(&auth.id);
    builder.build().execute(&state.db).await?;
    let user = load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| not_found("user_not_found"))?;
    Ok(HttpResponse::Ok().json(json!({"user": user})))
}

#[derive(Deserialize)]
pub struct DeleteAccountRequest {
    pub password: Option<String>,
    pub refresh_token: Option<String>,
    #[serde(alias = "refreshToken")]
    pub refresh_token_camel: Option<String>,
}

pub async fn delete_account(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<DeleteAccountRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let authorized = if let Some(password) = &body.password {
        let stored: Option<String> = sqlx::query_scalar("SELECT password_hash FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_optional(&state.db)
            .await?;
        match stored {
            Some(hash) => verify_password_async(password.clone(), hash).await,
            None => false,
        }
    } else if let Some(refresh) = body.refresh_token.as_deref().or(body.refresh_token_camel.as_deref()) {
        decode_refresh_token(
            &state.cfg.jwt_secret,
            &state.cfg.jwt_issuer,
            &state.cfg.jwt_audience,
            refresh,
        )
        .map(|(sub, _)| sub == auth.id)
        .unwrap_or(false)
    } else {
        return Err(ApiError::Forbidden("password_required".to_string()));
    };
    if !authorized {
        return Err(ApiError::Unauthorized);
    }
    // Soft-delete owned media first; the periodic purge job removes the
    // underlying S3 objects (merchant delete would only orphan them).
    sqlx::query(
        "UPDATE media_assets SET deleted_at = NOW() WHERE owner_id = $1 AND deleted_at IS NULL",
    )
    .bind(&auth.id)
    .execute(&state.db)
    .await?;
    sqlx::query("DELETE FROM merchants WHERE id = $1")
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

#[derive(Deserialize)]
pub struct CheckEmailParams {
    pub email: Option<String>,
    pub identifier: Option<String>,
    pub phone: Option<String>,
}

pub async fn check_email(
    state: web::Data<AppState>,
    req: HttpRequest,
    params: web::Query<CheckEmailParams>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "checkemail", &client_ip(&req), 20, 60).await?;
    let identifier = params
        .email
        .as_deref()
        .or(params.identifier.as_deref())
        .or(params.phone.as_deref())
        .unwrap_or_default()
        .trim();
    if identifier.is_empty() {
        return Err(bad_request("invalid_identifier"));
    }
    let normalized_phone = normalize_phone_for_lookup(identifier);
    let exists: bool = sqlx::query_scalar::<_, i64>(
        "SELECT COUNT(*) FROM merchants WHERE lower(email) = lower($1) OR phone = $1 OR phone_normalized = $2",
    )
    .bind(identifier)
    .bind(&normalized_phone)
    .fetch_one(&state.db)
    .await?
        > 0;
    Ok(HttpResponse::Ok().json(json!({"exists": exists})))
}

async fn issue_code(
    state: &AppState,
    table: &str,
    email: &str,
    user_id: &str,
) -> ApiResult<String> {
    let code = generate_code();
    let code_hash = sha256_hex(&code);
    let expires_at = Utc::now() + chrono::Duration::minutes(15);
    sqlx::query(&format!(
        "DELETE FROM {table} WHERE lower(email) = lower($1) AND used_at IS NULL"
    ))
    .bind(email)
    .execute(&state.db)
    .await?;
    sqlx::query(&format!(
        "INSERT INTO {table} (user_id, email, code_hash, expires_at) VALUES ($1,$2,$3,$4)"
    ))
    .bind(user_id)
    .bind(email)
    .bind(&code_hash)
    .bind(expires_at)
    .execute(&state.db)
    .await?;
    Ok(code)
}

async fn verify_code_row(
    state: &AppState,
    table: &str,
    email: &str,
    code: &str,
) -> ApiResult<bool> {
    let code_hash = sha256_hex(code);
    let valid: bool = sqlx::query_scalar(&format!(
        "SELECT EXISTS(SELECT 1 FROM {table} WHERE lower(email) = lower($1) \
         AND code_hash = $2 AND used_at IS NULL AND expires_at > NOW() AND attempts < 5)"
    ))
    .bind(email)
    .bind(&code_hash)
    .fetch_one(&state.db)
    .await
    .unwrap_or(false);
    if !valid {
        let _ = sqlx::query(&format!(
            "UPDATE {table} SET attempts = attempts + 1 \
             WHERE lower(email) = lower($1) AND used_at IS NULL AND expires_at > NOW()"
        ))
        .bind(email)
        .execute(&state.db)
        .await;
    }
    Ok(valid)
}

pub async fn verify_email(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<CodeRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "verifyemail", &client_ip(&req), 10, 300).await?;
    let identifier = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    let email_owned = resolve_user_by_identifier(&state, identifier)
        .await
        .map(|(_, e)| e)
        .unwrap_or_else(|| identifier.to_string());
    let email = email_owned.as_str();
    if !verify_code_row(&state, "email_verification_tokens", email, &body.code).await? {
        return Err(bad_request("invalid_code"));
    }
    sqlx::query(
        "UPDATE email_verification_tokens SET used_at = NOW() WHERE lower(email) = lower($1) AND used_at IS NULL",
    )
    .bind(email)
    .execute(&state.db)
    .await?;
    sqlx::query("UPDATE merchants SET is_verified = TRUE WHERE lower(email) = lower($1)")
        .bind(email)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({"verified": true})))
}

pub async fn request_email_verification(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<EmailOnlyRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "verifyreq", &client_ip(&req), 5, 900).await?;
    let identifier = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    if let Some((user_id, email)) = resolve_user_by_identifier(&state, identifier).await {
        if let Ok(code) = issue_code(&state, "email_verification_tokens", &email, &user_id).await {
            send_email(
                &state,
                &email,
                "Your GhassanStore verification code",
                &format!("Your verification code is: {code}\nIt expires in 15 minutes."),
            )
            .await;
        }
    }
    Ok(HttpResponse::Ok().json(json!({})))
}

#[derive(Deserialize)]
pub struct EmailOnlyRequest {
    pub email: Option<String>,
    pub identifier: Option<String>,
}

pub async fn request_password_reset(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<EmailOnlyRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "resetreq", &client_ip(&req), 5, 900).await?;
    let identifier = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    if let Some((user_id, email)) = resolve_user_by_identifier(&state, identifier).await {
        let code = issue_code(&state, "password_reset_tokens", &email, &user_id).await?;
        send_email(
            &state,
            &email,
            "Your GhassanStore password reset code",
            &format!("Your password reset code is: {code}\nIt expires in 15 minutes."),
        )
        .await;
    }
    Ok(HttpResponse::Ok().json(json!({})))
}

pub async fn verify_reset_code(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<CodeRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "resetver", &client_ip(&req), 10, 900).await?;
    let identifier = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    let email_owned = resolve_user_by_identifier(&state, identifier)
        .await
        .map(|(_, e)| e)
        .unwrap_or_else(|| identifier.to_string());
    let email = email_owned.as_str();
    let valid = verify_code_row(&state, "password_reset_tokens", email, &body.code).await?;
    Ok(HttpResponse::Ok().json(json!({"valid": valid})))
}

pub async fn reset_password(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<ResetPasswordRequest>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "resetapply", &client_ip(&req), 5, 900).await?;
    if body.new_password.len() < 8 {
        return Err(bad_request("invalid_password"));
    }
    let identifier = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    let email_owned = resolve_user_by_identifier(&state, identifier)
        .await
        .map(|(_, e)| e)
        .unwrap_or_else(|| identifier.to_string());
    let email = email_owned.as_str();
    if !verify_code_row(&state, "password_reset_tokens", email, &body.code).await? {
        return Err(bad_request("invalid_code"));
    }
    let hash = hash_password_async(body.new_password.clone()).await?;
    let user_id: Option<String> = sqlx::query_scalar(
        "SELECT user_id FROM password_reset_tokens WHERE lower(email) = lower($1) AND used_at IS NULL ORDER BY created_at DESC LIMIT 1",
    )
    .bind(email)
    .fetch_optional(&state.db)
    .await?;
    let Some(user_id) = user_id else {
        return Err(bad_request("invalid_code"));
    };
    sqlx::query("UPDATE merchants SET password_hash = $2 WHERE id = $1")
        .bind(&user_id)
        .bind(&hash)
        .execute(&state.db)
        .await?;
    sqlx::query(
        "UPDATE password_reset_tokens SET used_at = NOW() WHERE lower(email) = lower($1) AND used_at IS NULL",
    )
    .bind(email)
    .execute(&state.db)
    .await?;
    sqlx::query("DELETE FROM refresh_tokens WHERE user_id = $1")
        .bind(&user_id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

#[derive(Deserialize)]
pub struct PushRegisterRequest {
    pub token: Option<String>,
    pub fcm_token: Option<String>,
    pub platform: Option<String>,
}

pub async fn push_register(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<PushRegisterRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let token = body
        .token
        .as_deref()
        .or(body.fcm_token.as_deref())
        .unwrap_or_default()
        .trim();
    if token.is_empty() {
        return Err(bad_request("invalid_token"));
    }
    sqlx::query("DELETE FROM push_tokens WHERE token = $1 AND user_id <> $2")
        .bind(token)
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    sqlx::query(
        "INSERT INTO push_tokens (user_id, token, platform) VALUES ($1,$2,$3) \
         ON CONFLICT (user_id, token) DO UPDATE SET last_seen_at = NOW()",
    )
    .bind(&auth.id)
    .bind(token)
    .bind(body.platform.as_deref().unwrap_or("android"))
    .execute(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({"ok": true})))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/auth/login", web::post().to(login))
        .route("/api/v1/auth/register", web::post().to(register))
        .route("/api/v1/auth/google-login", web::post().to(google_login))
        .route("/api/v1/auth/facebook-login", web::post().to(facebook_login))
        .route("/api/v1/auth/firebase-login", web::post().to(firebase_login))
        .route("/api/v1/auth/logout", web::post().to(logout))
        .route("/api/v1/auth/refresh", web::post().to(refresh))
        .route("/api/v1/auth/me", web::get().to(me))
        .route("/api/v1/auth/professional-mode", web::post().to(professional_mode))
        .route("/api/v1/auth/professional-mode/deactivate", web::post().to(deactivate_professional_mode))
        .route("/api/v1/auth/profile", web::put().to(update_profile))
        .route("/api/v1/auth/account", web::delete().to(delete_account))
        .route("/api/v1/auth/check-email", web::get().to(check_email))
        .route("/api/v1/auth/verify-email", web::post().to(verify_email))
        .route("/api/v1/auth/request-email-verification", web::post().to(request_email_verification))
        .route("/api/v1/auth/request-password-reset", web::post().to(request_password_reset))
        .route("/api/v1/auth/verify-reset-code", web::post().to(verify_reset_code))
        .route("/api/v1/auth/reset-password", web::post().to(reset_password))
        .route("/api/v1/auth/push/register", web::post().to(push_register));
}
