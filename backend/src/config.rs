use anyhow::{Context, Result};

#[derive(Clone, Debug)]
pub struct Config {
    pub bind_addr: String,
    pub workers: usize,
    pub database_url: String,
    pub db_conns: u32,
    pub redis_url: Option<String>,
    pub redis_required: bool,
    pub jwt_secret: String,
    pub jwt_issuer: String,
    pub jwt_audience: String,
    pub access_ttl_secs: i64,
    pub refresh_ttl_secs: i64,
    pub public_base_url: String,
    pub cors_origin: String,
    pub ai_quota_per_day: i64,
    pub upload_daily_quota_mb: i64,
    pub ws_max_connections: usize,
    pub nvidia_api_key: Option<String>,
    pub nvidia_base_url: String,
    pub nvidia_chat_model: String,
    pub google_client_id: Option<String>,
    pub firebase_api_key: Option<String>,
    pub fcm_service_account_path: String,
    pub paypal_client_id: Option<String>,
    pub paypal_secret: Option<String>,
    pub paypal_webhook_id: Option<String>,
    pub paypal_mode: String,
    pub paypal_monthly_amount: String,
    pub paypal_yearly_amount: String,
    pub paypal_currency: String,
    pub trust_proxy_headers: bool,
    pub agora_app_id: Option<String>,
    pub agora_app_certificate: Option<String>,
    pub turn_urls: Vec<String>,
    pub turn_user: Option<String>,
    pub turn_pass: Option<String>,
    pub facebook_app_id: Option<String>,
    pub facebook_app_secret: Option<String>,
    pub android_package_name: String,
    pub android_sha256_fingerprint: String,
    pub resend_api_key: Option<String>,
    pub resend_from_email: String,
    pub metrics_token: Option<String>,
    pub storage_endpoint: String,
    pub storage_bucket: String,
    pub storage_region: String,
    pub storage_access_key_id: Option<String>,
    pub storage_secret_access_key: Option<String>,
    pub storage_public_base_url: String,
    pub storage_max_bytes: i64,
    pub storage_presign_ttl_secs: i64,
    pub storage_virtual_host: bool,
}

fn env_opt(key: &str) -> Option<String> {
    std::env::var(key).ok().filter(|v| !v.is_empty())
}

fn env_or(key: &str, default: &str) -> String {
    env_opt(key).unwrap_or_else(|| default.to_string())
}

fn env_i64(key: &str, default: i64) -> i64 {
    std::env::var(key)
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(default)
}

fn env_bool(key: &str, default: bool) -> bool {
    match std::env::var(key).ok().as_deref() {
        Some("1") | Some("true") | Some("TRUE") => true,
        Some("0") | Some("false") | Some("FALSE") => false,
        _ => default,
    }
}

impl Config {
    pub fn from_env() -> Result<Self> {
        let database_url = match env_opt("DATABASE_URL") {
            Some(url) => url,
            None => {
                let host = env_or("POSTGRES_HOST", "127.0.0.1");
                let port = env_or("POSTGRES_PORT", "5432");
                let db = env_or("POSTGRES_DB", "ghassanstore");
                let user = env_or("POSTGRES_USER", "ghassan");
                let pass = env_or("POSTGRES_PASSWORD", "");
                let sslmode = env_or("POSTGRES_SSLMODE", "prefer");
                if pass.is_empty() {
                    format!("postgres://{user}@{host}:{port}/{db}?sslmode={sslmode}")
                } else {
                    format!("postgres://{user}:{pass}@{host}:{port}/{db}?sslmode={sslmode}")
                }
            }
        };

        let jwt_secret = env_opt("JWT_SECRET").context("JWT_SECRET is required")?;
        anyhow::ensure!(
            jwt_secret.len() >= 32,
            "JWT_SECRET must be at least 32 characters"
        );

        let redis_url = env_opt("REDIS_URL").or_else(|| {
            let host = env_opt("REDIS_HOST")?;
            let port = std::env::var("REDIS_PORT").unwrap_or_else(|_| "6379".into());
            let pass = env_opt("REDIS_PASSWORD").unwrap_or_default();
            if pass.is_empty() {
                Some(format!("redis://{host}:{port}"))
            } else {
                let user = env_or("REDIS_USERNAME", "default");
                Some(format!("redis://{user}:{pass}@{host}:{port}"))
            }
        });

        Ok(Self {
            bind_addr: env_or("BIND_ADDR", "0.0.0.0:8080"),
            workers: env_i64("WORKERS", 0).max(0) as usize,
            database_url,
            db_conns: env_i64("DB_CONNS", 6).clamp(1, 32) as u32,
            redis_url,
            redis_required: env_bool("REDIS_REQUIRED", false),
            jwt_secret,
            jwt_issuer: env_or("JWT_ISSUER", "ghassanstore"),
            jwt_audience: env_or("JWT_AUDIENCE", "ghassanstore-api"),
            access_ttl_secs: env_i64("ACCESS_TOKEN_TTL_SECS", 900).clamp(60, 86_400),
            refresh_ttl_secs: env_i64("REFRESH_TOKEN_TTL_SECS", 604_800).clamp(3600, 31_536_000),

            public_base_url: env_or("PUBLIC_BASE_URL", "http://localhost:8080")
                .trim_end_matches('/')
                .to_string(),
            cors_origin: env_or("CORS_ORIGIN", "https://ghassanstore.ma"),
            ai_quota_per_day: env_i64("AI_QUOTA_PER_DAY", 100).max(0),
            upload_daily_quota_mb: env_i64("UPLOAD_DAILY_QUOTA_MB", 512).max(0),
            ws_max_connections: env_i64("WS_MAX_CONNECTIONS", 8000).max(0) as usize,
            nvidia_api_key: env_opt("NVIDIA_API_KEY"),
            nvidia_base_url: env_or("NVIDIA_BASE_URL", "https://integrate.api.nvidia.com")
                .trim_end_matches('/')
                .to_string(),
            nvidia_chat_model: env_or(
                "NVIDIA_CHAT_MODEL",
                "qwen/qwen4-35b-a3b",
            ),
            google_client_id: env_opt("GOOGLE_CLIENT_ID"),
            firebase_api_key: env_opt("FIREBASE_API_KEY"),
            fcm_service_account_path: env_or(
                "FIREBASE_SERVICE_ACCOUNT_JSON",
                "config/fcm-service.json",
            ),
            paypal_client_id: env_opt("PAYPAL_CLIENT_ID"),
            paypal_secret: env_opt("PAYPAL_SECRET"),
            paypal_webhook_id: env_opt("PAYPAL_WEBHOOK_ID"),
            paypal_mode: env_or("PAYPAL_MODE", "sandbox"),
            paypal_monthly_amount: env_or("PAYPAL_MONTHLY_AMOUNT", "4.99"),
            paypal_yearly_amount: env_or("PAYPAL_YEARLY_AMOUNT", "49.99"),
            paypal_currency: env_or("PAYPAL_CURRENCY", "USD"),
            trust_proxy_headers: env_bool("TRUST_PROXY_HEADERS", false),
            agora_app_id: env_opt("AGORA_APP_ID"),
            agora_app_certificate: env_opt("AGORA_APP_CERTIFICATE"),
            turn_urls: env_opt("TURN_URLS")
                .map(|raw| {
                    raw.split(',')
                        .map(|s| s.trim().to_string())
                        .filter(|s| !s.is_empty())
                        .collect()
                })
                .unwrap_or_default(),
            turn_user: env_opt("TURN_USER"),
            turn_pass: env_opt("TURN_PASS"),
            facebook_app_id: env_opt("FACEBOOK_APP_ID"),
            facebook_app_secret: env_opt("FACEBOOK_APP_SECRET"),
            android_package_name: env_or("ANDROID_PACKAGE_NAME", "com.example.ghassanstore"),
            android_sha256_fingerprint: env_or("ANDROID_SHA256_FINGERPRINT", ""),
            resend_api_key: env_opt("RESEND_API_KEY"),
            resend_from_email: env_or(
                "RESEND_FROM_EMAIL",
                "GhassanStore <no-reply@ghassanstore.ma>",
            ),
            metrics_token: env_opt("METRICS_TOKEN"),
            storage_endpoint: env_or("STORAGE_UPLOAD_ENDPOINT", "")
                .trim_end_matches('/')
                .to_string(),
            storage_bucket: env_or("STORAGE_UPLOAD_BUCKET", ""),
            storage_region: env_or("STORAGE_UPLOAD_REGION", "us-east-2"),
            storage_access_key_id: env_opt("STORAGE_UPLOAD_ACCESS_KEY_ID"),
            storage_secret_access_key: env_opt("STORAGE_UPLOAD_SECRET_ACCESS_KEY"),
            storage_public_base_url: env_or("STORAGE_UPLOAD_PUBLIC_BASE", "")
                .trim_end_matches('/')
                .to_string(),
            storage_max_bytes: env_i64("STORAGE_UPLOAD_MAX_BYTES", 67_108_864).max(0),
            storage_presign_ttl_secs: env_i64("STORAGE_UPLOAD_EXPIRES", 900).clamp(60, 3600),
            storage_virtual_host: env_bool("STORAGE_VIRTUAL_HOST", false),
        })
    }

    pub fn paypal_base_url(&self) -> &'static str {
        if self.paypal_mode == "live" {
            "https://api-m.paypal.com"
        } else {
            "https://api-m.sandbox.paypal.com"
        }
    }
}
