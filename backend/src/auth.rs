use std::future::{ready, Ready};

use actix_web::{dev::Payload, web, FromRequest, HttpRequest};
use argon2::password_hash::{rand_core::OsRng, PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::Argon2;
use chrono::Utc;
use jsonwebtoken::{decode, encode, Algorithm, DecodingKey, EncodingKey, Header, Validation};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::error::{ApiError, ApiResult};
use crate::state::AppState;


pub fn hash_password(password: &str) -> ApiResult<String> {
    let salt = SaltString::generate(&mut OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|hash| hash.to_string())
        .map_err(|err| ApiError::Internal(anyhow::anyhow!(err.to_string())))
}

pub fn verify_password(password: &str, hash: &str) -> bool {
    PasswordHash::new(hash).map_or(false, |parsed| {
        Argon2::default()
            .verify_password(password.as_bytes(), &parsed)
            .is_ok()
    })
}

pub async fn hash_password_async(password: String) -> ApiResult<String> {
    tokio::task::spawn_blocking(move || hash_password(&password))
        .await
        .map_err(|err| ApiError::Internal(err.into()))?
}

pub async fn verify_password_async(password: String, hash: String) -> bool {
    tokio::task::spawn_blocking(move || verify_password(&password, &hash))
        .await
        .unwrap_or(false)
}

pub fn sha256_hex(input: &str) -> String {
    let digest = Sha256::digest(input.as_bytes());
    digest.iter().map(|b| format!("{b:02x}")).collect()
}


#[derive(Debug, Serialize, Deserialize)]
pub struct AccessClaims {
    pub sub: String,
    pub email: String,
    pub iat: i64,
    pub exp: i64,
    #[serde(rename = "type")]
    pub typ: String,
    pub iss: String,
    pub aud: String,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct RefreshClaims {
    pub sub: String,
    pub jti: String,
    pub iat: i64,
    pub exp: i64,
    #[serde(rename = "type")]
    pub typ: String,
    pub iss: String,
    pub aud: String,
}

pub struct TokenPair {
    pub access_token: String,
    pub refresh_token: String,
}

fn now_secs() -> i64 {
    Utc::now().timestamp()
}

pub fn create_access_token(
    secret: &str,
    issuer: &str,
    audience: &str,
    user_id: &str,
    email: &str,
    ttl_secs: i64,
) -> ApiResult<String> {
    let now = now_secs();
    let claims = AccessClaims {
        sub: user_id.to_string(),
        email: email.to_string(),
        iat: now,
        exp: now + ttl_secs,
        typ: "access".to_string(),
        iss: issuer.to_string(),
        aud: audience.to_string(),
    };
    encode(
        &Header::default(),
        &claims,
        &EncodingKey::from_secret(secret.as_bytes()),
    )
    .map_err(|err| ApiError::Internal(err.into()))
}

pub fn create_refresh_token(
    secret: &str,
    issuer: &str,
    audience: &str,
    user_id: &str,
    ttl_secs: i64,
) -> ApiResult<(String, String)> {
    let now = now_secs();
    let jti = uuid::Uuid::new_v4().simple().to_string();
    let claims = RefreshClaims {
        sub: user_id.to_string(),
        jti: jti.clone(),
        iat: now,
        exp: now + ttl_secs,
        typ: "refresh".to_string(),
        iss: issuer.to_string(),
        aud: audience.to_string(),
    };
    let token = encode(
        &Header::default(),
        &claims,
        &EncodingKey::from_secret(secret.as_bytes()),
    )
    .map_err(|err| ApiError::Internal(err.into()))?;
    Ok((token, jti))
}

fn decode_with<T: serde::de::DeserializeOwned>(
    secret: &str,
    token: &str,
) -> Result<T, ApiError> {
    let mut validation = Validation::new(Algorithm::HS256);
    validation.validate_exp = true;
    validation.validate_aud = false;
    validation.leeway = 0;
    decode::<T>(token, &DecodingKey::from_secret(secret.as_bytes()), &validation)
        .map(|data| data.claims)
        .map_err(|_| ApiError::Unauthorized)
}

pub fn decode_access_token(secret: &str, issuer: &str, audience: &str, token: &str) -> ApiResult<String> {
    let claims: AccessClaims = decode_with(secret, token)?;
    let now = now_secs();
    if claims.typ != "access"
        || claims.iss != issuer
        || claims.aud != audience
        || claims.iat > now + 60
    {
        return Err(ApiError::Unauthorized);
    }
    Ok(claims.sub)
}

pub fn decode_refresh_token(
    secret: &str,
    issuer: &str,
    audience: &str,
    token: &str,
) -> ApiResult<(String, String)> {
    let claims: RefreshClaims = decode_with(secret, token)?;
    let now = now_secs();
    if claims.typ != "refresh"
        || claims.iss != issuer
        || claims.aud != audience
        || claims.iat > now + 60
    {
        return Err(ApiError::Unauthorized);
    }
    Ok((claims.sub, claims.jti))
}

pub async fn issue_token_pair_exec<'e, E>(
    exec: E,
    cfg: &crate::config::Config,
    user_id: &str,
    email: &str,
    family_id: Option<&str>,
) -> ApiResult<TokenPair>
where
    E: sqlx::Executor<'e, Database = sqlx::Postgres>,
{
    let access_token = create_access_token(
        &cfg.jwt_secret,
        &cfg.jwt_issuer,
        &cfg.jwt_audience,
        user_id,
        email,
        cfg.access_ttl_secs,
    )?;
    let (refresh_token, jti) =
        create_refresh_token(&cfg.jwt_secret, &cfg.jwt_issuer, &cfg.jwt_audience, user_id, cfg.refresh_ttl_secs)?;
    let token_hash = sha256_hex(&refresh_token);
    let family = family_id.unwrap_or(&jti).to_string();
    let expires_at = Utc::now() + chrono::Duration::seconds(cfg.refresh_ttl_secs);
    sqlx::query(
        "INSERT INTO refresh_tokens (id, user_id, token_hash, family_id, expires_at) \
         VALUES ($1,$2,$3,$4,$5)",
    )
    .bind(&jti)
    .bind(user_id)
    .bind(&token_hash)
    .bind(&family)
    .bind(expires_at)
    .execute(exec)
    .await?;
    Ok(TokenPair {
        access_token,
        refresh_token,
    })
}

pub async fn issue_token_pair(
    state: &AppState,
    user_id: &str,
    email: &str,
    family_id: Option<&str>,
) -> ApiResult<TokenPair> {
    issue_token_pair_exec(&state.db, &state.cfg, user_id, email, family_id).await
}


#[derive(Clone, Debug)]
pub struct AuthUser {
    pub id: String,
}

impl FromRequest for AuthUser {
    type Error = ApiError;
    type Future = Ready<Result<Self, Self::Error>>;

    fn from_request(req: &HttpRequest, _payload: &mut Payload) -> Self::Future {
        let result = (|| {
            let header = req
                .headers()
                .get("Authorization")
                .and_then(|value| value.to_str().ok())
                .ok_or(ApiError::Unauthorized)?;
            let token = header
                .strip_prefix("Bearer ")
                .or_else(|| header.strip_prefix("bearer "))
                .ok_or(ApiError::Unauthorized)?;
            let state = req
                .app_data::<web::Data<AppState>>()
                .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("missing app state")))?;
            let id = decode_access_token(
                &state.cfg.jwt_secret,
                &state.cfg.jwt_issuer,
                &state.cfg.jwt_audience,
                token.trim(),
            )?;
            Ok(AuthUser { id })
        })();
        ready(result)
    }
}

pub async fn require_active(state: &AppState, user_id: &str) -> ApiResult<()> {
    if let Some(mut conn) = state.redis.clone() {
        use redis::AsyncCommands;
        if let Ok(Some(_)) = conn.get::<_, Option<String>>(format!("gs_ban:{user_id}")).await {
            return Err(ApiError::Forbidden("account_suspended".to_string()));
        }
    }
    let banned: Option<bool> = sqlx::query_scalar("SELECT is_banned FROM merchants WHERE id = $1")
        .bind(user_id)
        .fetch_optional(&state.db)
        .await?;
    match banned {
        Some(false) => Ok(()),
        _ => {
            if banned == Some(true) {
                if let Some(mut conn) = state.redis.clone() {
                    use redis::AsyncCommands;
                    let _ = conn.set_ex::<_, _, ()>(format!("gs_ban:{user_id}"), "1", 60).await;
                }
            }
            Err(ApiError::Forbidden("account_suspended".to_string()))
        }
    }
}

pub async fn require_admin(state: &AppState, user_id: &str) -> ApiResult<()> {
    let row: Option<(bool, bool)> =
        sqlx::query_as("SELECT is_admin, is_banned FROM merchants WHERE id = $1")
            .bind(user_id)
            .fetch_optional(&state.db)
            .await?;
    match row {
        Some((true, false)) => Ok(()),
        _ => Err(ApiError::Forbidden("forbidden".to_string())),
    }
}

pub async fn require_professional(state: &AppState, user_id: &str) -> ApiResult<()> {
    require_active(state, user_id).await?;
    let account_type: Option<String> =
        sqlx::query_scalar("SELECT account_type FROM merchants WHERE id = $1")
            .bind(user_id)
            .fetch_optional(&state.db)
            .await?;
    if account_type.as_deref() == Some("professional") {
        Ok(())
    } else {
        Err(ApiError::Forbidden("merchant_only".to_string()))
    }
}

pub async fn check_rate_limit(
    state: &AppState,
    bucket: &str,
    key: &str,
    limit: i64,
    window_secs: u64,
) -> ApiResult<()> {
    if limit <= 0 {
        return Ok(());
    }
    let redis_key = format!("rl:{bucket}:{key}");
    // Redis path when available; any Redis failure falls through to the
    // in-memory limiter below so limits fail closed instead of open.
    if state.redis.is_some() {
        if let Some(count) = state.redis_incr(&redis_key, window_secs).await {
            if count > limit {
                return Err(ApiError::RateLimited("rate_limited".to_string()));
            }
            return Ok(());
        }
    }
    let now = std::time::Instant::now();
    let mut map = state
        .rl_fallback
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    if map.len() > 100_000 {
        map.clear();
    }
    let entry = map.entry(redis_key).or_insert((0, now));
    if now.duration_since(entry.1).as_secs() >= window_secs {
        *entry = (0, now);
    }
    entry.0 += 1;
    if entry.0 > limit {
        Err(ApiError::RateLimited("rate_limited".to_string()))
    } else {
        Ok(())
    }
}
