use actix_web::{web, HttpRequest, HttpResponse};
use chrono::Utc;
use rand::Rng;
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{
    check_rate_limit, create_access_token, decode_refresh_token, hash_password,
    issue_token_pair, require_active, sha256_hex, verify_password, AuthUser,
};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{load_merchant_json, merchant_json, refresh_response, row_json, token_response};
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

async fn send_email(state: &AppState, to: &str, subject: &str, text: &str) {
    let api_key = std::env::var("RESEND_API_KEY").ok().filter(|v| !v.is_empty());
    let Some(api_key) = api_key else {
        log::info!("email to {to}: {subject} (RESEND_API_KEY unset, skipped)");
        return;
    };
    let from = std::env::var("RESEND_FROM_EMAIL")
        .unwrap_or_else(|_| "GhassanStore <no-reply@ghassanstore.ma>".to_string());
    let result = state
        .http
        .post("https://api.resend.com/emails")
        .bearer_auth(api_key)
        .json(&json!({"from": from, "to": [to], "subject": subject, "text": text}))
        .send()
        .await;
    if let Err(err) = result {
        log::warn!("resend email failed: {err}");
    }
}

fn generate_code() -> String {
    format!("{:06}", rand::thread_rng().gen_range(0..1_000_000))
}

async fn find_or_create_social(
    state: &AppState,
    provider: &str,
    subject: &str,
    email: Option<&str>,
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
    let by_email: Option<String> =
        sqlx::query_scalar("SELECT id FROM merchants WHERE lower(email) = lower($1)")
            .bind(&email_value)
            .fetch_optional(&state.db)
            .await?;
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
         VALUES ($1,$2,$3,$4) ON CONFLICT (provider, provider_subject) DO NOTHING",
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
    if !email.contains('@') || body.password.len() < 8 || body.name.trim().is_empty() {
        return Err(bad_request("invalid_register"));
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
    let password_hash = hash_password(&body.password)?;
    sqlx::query(
        "INSERT INTO merchants (id, name, phone, email, password_hash) VALUES ($1,$2,$3,$4,$5)",
    )
    .bind(&user_id)
    .bind(body.name.trim())
    .bind(body.phone.as_deref().unwrap_or_default())
    .bind(&email)
    .bind(&password_hash)
    .execute(&state.db)
    .await?;
    sqlx::query(
        "INSERT INTO auth_identities (user_id, provider, provider_subject, email) \
         VALUES ($1,'email',$2,$2)",
    )
    .bind(&user_id)
    .bind(&email)
    .execute(&state.db)
    .await?;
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
    let row = sqlx::query(
        "SELECT id, password_hash, is_banned FROM merchants \
         WHERE lower(email) = lower($1) OR phone = $1 \
         ORDER BY (lower(email) = lower($1)) DESC LIMIT 1",
    )
    .bind(&identifier)
    .fetch_optional(&state.db)
    .await?;
    let Some(row) = row else {
        return Err(ApiError::Unauthorized);
    };
    use sqlx::Row;
    let stored_hash: Option<String> = row.try_get("password_hash").unwrap_or(None);
    let Some(stored_hash) = stored_hash else {
        return Err(ApiError::Unauthorized);
    };
    if !verify_password(&body.password, &stored_hash) {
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
    let (subject, email, name, avatar): (String, Option<String>, Option<String>, Option<String>) =
        match provider {
            "google" => {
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
                if let Some(expected_aud) = &state.cfg.google_client_id {
                    if resp.get("aud").and_then(Value::as_str) != Some(expected_aud.as_str()) {
                        return Err(ApiError::Unauthorized);
                    }
                }
                let subject = resp
                    .get("sub")
                    .and_then(Value::as_str)
                    .ok_or(ApiError::Unauthorized)?
                    .to_string();
                (
                    subject,
                    resp.get("email").and_then(Value::as_str).map(str::to_string),
                    resp.get("name").and_then(Value::as_str).map(str::to_string),
                    resp.get("picture").and_then(Value::as_str).map(str::to_string),
                )
            }
            "facebook" => {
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
                    resp.get("name").and_then(Value::as_str).map(str::to_string),
                    picture,
                )
            }
            _ => {
                // firebase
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
                    user.get("displayName")
                        .and_then(Value::as_str)
                        .map(str::to_string),
                    user.get("photoUrl")
                        .and_then(Value::as_str)
                        .map(str::to_string),
                )
            }
        };
    let user = find_or_create_social(&state, provider, &subject, email.as_deref(), name.as_deref(), avatar.as_deref()).await?;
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
        "SELECT family_id, used_at, expires_at, user_id FROM refresh_tokens \
         WHERE token_hash = $1 FOR UPDATE",
    )
    .bind(&token_hash)
    .fetch_optional(&mut *tx)
    .await?;

    let Some(row) = row else {
        // Maybe a recently consumed token (grace replay) or theft.
        let tombstone: Option<(String, chrono::DateTime<Utc>)> = sqlx::query_as(
            "SELECT user_id, consumed_at FROM refresh_token_reuse WHERE token_hash = $1",
        )
        .bind(&token_hash)
        .fetch_optional(&mut *tx)
        .await?;
        return match tombstone {
            Some((uid, consumed_at)) if Utc::now() - consumed_at <= chrono::Duration::seconds(15) => {
                let email: String = sqlx::query_scalar("SELECT email FROM merchants WHERE id = $1")
                    .bind(&uid)
                    .fetch_optional(&mut *tx)
                    .await?
                    .unwrap_or_default();
                let pair = issue_token_pair(&state, &uid, &email, None).await?;
                tx.commit().await?;
                Ok(HttpResponse::Ok().json(refresh_response(&pair.access_token, &pair.refresh_token)))
            }
            _ => Err(invalid()),
        };
    };

    let family_id: Option<String> = row.try_get("family_id").ok().flatten();
    let used_at: Option<chrono::DateTime<Utc>> = row.try_get("used_at").ok().flatten();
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

    if used_at.is_some() {
        // Replay of a consumed token.
        let consumed_recently = used_at
            .map(|t| Utc::now() - t <= chrono::Duration::seconds(15))
            .unwrap_or(false);
        if consumed_recently {
            if let Some(family) = &family_id {
                let _ = sqlx::query(
                    "DELETE FROM refresh_tokens WHERE family_id = $1 AND used_at IS NOT NULL",
                )
                .bind(family)
                .execute(&mut *tx)
                .await;
            }
            let pair = issue_token_pair(&state, &user_id, &email, family_id.as_deref()).await?;
            tx.commit().await?;
            return Ok(HttpResponse::Ok()
                .json(refresh_response(&pair.access_token, &pair.refresh_token)));
        }
        // Theft signal: revoke the whole family.
        if let Some(family) = &family_id {
            sqlx::query("DELETE FROM refresh_tokens WHERE family_id = $1")
                .bind(family)
                .execute(&mut *tx)
                .await?;
        }
        return Err(invalid());
    }

    let pair = issue_token_pair(&state, &user_id, &email, family_id.as_deref()).await?;
    sqlx::query(
        "UPDATE refresh_tokens SET used_at = NOW(), replaced_by = $2 WHERE token_hash = $1",
    )
    .bind(&token_hash)
    .bind(&pair.refresh_jti)
    .execute(&mut *tx)
    .await?;
    sqlx::query(
        "INSERT INTO refresh_token_reuse (token_hash, user_id) VALUES ($1,$2) \
         ON CONFLICT (token_hash) DO NOTHING",
    )
    .bind(&token_hash)
    .bind(&user_id)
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

pub async fn professional_mode(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    sqlx::query("UPDATE merchants SET account_type = 'professional' WHERE id = $1")
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    let user = load_merchant_json(&state.db, &auth.id)
        .await
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("user vanished")))?;
    Ok(HttpResponse::Ok().json(json!({"user": user})))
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
        if let Some(v) = value {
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
        // Nothing to update: return current profile.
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
    let authorized = if let Some(password) = &body.password {
        let stored: Option<String> = sqlx::query_scalar("SELECT password_hash FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_optional(&state.db)
            .await?;
        stored.map(|hash| verify_password(password, &hash)).unwrap_or(false)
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
    let exists: bool = sqlx::query_scalar::<_, i64>(
        "SELECT COUNT(*) FROM merchants WHERE lower(email) = lower($1) OR phone = $1",
    )
    .bind(identifier)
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
    let email = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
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
    let email = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    let user_id: Option<String> =
        sqlx::query_scalar("SELECT id FROM merchants WHERE lower(email) = lower($1)")
            .bind(email)
            .fetch_optional(&state.db)
            .await?;
    if let Some(user_id) = user_id {
        let code = issue_code(&state, "password_reset_tokens", email, &user_id).await?;
        send_email(
            &state,
            email,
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
    let email = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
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
    let email = body.email.as_deref().or(body.identifier.as_deref()).unwrap_or_default();
    if !verify_code_row(&state, "password_reset_tokens", email, &body.code).await? {
        return Err(bad_request("invalid_code"));
    }
    let hash = hash_password(&body.new_password)?;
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
        .route("/api/v1/auth/profile", web::put().to(update_profile))
        .route("/api/v1/auth/account", web::delete().to(delete_account))
        .route("/api/v1/auth/check-email", web::get().to(check_email))
        .route("/api/v1/auth/verify-email", web::post().to(verify_email))
        .route("/api/v1/auth/request-password-reset", web::post().to(request_password_reset))
        .route("/api/v1/auth/verify-reset-code", web::post().to(verify_reset_code))
        .route("/api/v1/auth/reset-password", web::post().to(reset_password))
        .route("/api/v1/auth/push/register", web::post().to(push_register));
}

// Re-exported for route modules that build user JSON from a merchant row.
pub fn public_user(row: &Value) -> Value {
    merchant_json(row)
}

pub async fn load_user_value(state: &AppState, user_id: &str) -> ApiResult<Value> {
    load_merchant_json(&state.db, user_id)
        .await
        .ok_or_else(|| not_found("user_not_found"))
}

pub fn _unused(_: &HttpResponse) {}
