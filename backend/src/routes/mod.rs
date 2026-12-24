pub mod admin;
pub mod ai;
pub mod auth;
pub mod calls;
pub mod chat_ws;
pub mod conversations;
pub mod health;
pub mod media;
pub mod orders;
pub mod payments;
pub mod products;
pub mod reels;
pub mod social;

use actix_web::{web, HttpRequest};

/// Client IP for rate-limit keys. Only trusts X-Forwarded-For when explicitly
/// enabled behind a trusted reverse proxy (`TRUST_PROXY_HEADERS=1`); otherwise a
/// client could spoof the header to bypass every rate limit.
pub fn client_ip(req: &HttpRequest) -> String {
    let trusted = req
        .app_data::<web::Data<crate::state::AppState>>()
        .map(|s| s.cfg.trust_proxy_headers)
        .unwrap_or(false);
    if trusted {
        if let Some(forwarded) = req.headers().get("x-forwarded-for") {
            if let Ok(value) = forwarded.to_str() {
                if let Some(first) = value.split(',').next() {
                    let first = first.trim();
                    if !first.is_empty() && first.parse::<std::net::IpAddr>().is_ok() {
                        return first.to_string();
                    }
                }
            }
        }
    }
    req.peer_addr()
        .map(|addr| addr.ip().to_string())
        .unwrap_or_else(|| "unknown".to_string())
}

/// Optional bearer auth: Some(user_id) when a valid access token is present.
pub fn optional_user_id(req: &HttpRequest, state: &crate::state::AppState) -> Option<String> {
    let header = req.headers().get("Authorization")?.to_str().ok()?;
    let token = header
        .strip_prefix("Bearer ")
        .or_else(|| header.strip_prefix("bearer "))?;
    crate::auth::decode_access_token(
        &state.cfg.jwt_secret,
        &state.cfg.jwt_issuer,
        &state.cfg.jwt_audience,
        token.trim(),
    )
    .ok()
}
