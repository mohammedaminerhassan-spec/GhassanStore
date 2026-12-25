use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use redis::aio::ConnectionManager;
use sqlx::PgPool;
use tokio::sync::mpsc;

use crate::config::Config;

/// user_id -> Vec<(conn_id, analytics_only, sender)>
pub type WsSenders = Arc<Mutex<HashMap<String, Vec<(String, bool, mpsc::Sender<String>)>>>>;

#[derive(Clone)]
pub struct FcmServiceAccount {
    pub project_id: String,
    pub client_email: String,
    pub private_key: String,
}

#[derive(Clone)]
pub struct AppState {
    pub db: PgPool,
    pub redis: Option<ConnectionManager>,
    pub cfg: Config,
    pub http: reqwest::Client,
    pub ws_senders: WsSenders,
    pub paypal_token: Arc<Mutex<Option<(String, std::time::Instant)>>>,
    pub fcm_token: Arc<Mutex<Option<(String, std::time::Instant)>>>,
    pub fcm_sa: Arc<Mutex<Option<FcmServiceAccount>>>,
    /// In-memory rate-limit fallback used when Redis is unavailable (fail-closed).
    pub rl_fallback: Arc<Mutex<std::collections::HashMap<String, (i64, std::time::Instant)>>>,
    /// Unique id of this process; used to avoid echoing own Redis fan-out frames.
    pub instance_id: String,
}

impl AppState {
    pub async fn redis_incr(&self, key: &str, ttl_secs: u64) -> Option<i64> {
        let mut conn = self.redis.as_ref()?.clone();
        use redis::AsyncCommands;
        let value: i64 = conn.incr(key, 1).await.ok()?;
        if value == 1 {
            let _: Result<(), redis::RedisError> = conn.expire(key, ttl_secs as i64).await;
        }
        Some(value)
    }
}
