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
