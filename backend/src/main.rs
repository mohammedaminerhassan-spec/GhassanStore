use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use actix_cors::Cors;
use actix_web::{middleware, web, App, HttpServer};
use anyhow::Context;

mod auth;
mod config;
mod db;
mod error;
mod models;
mod push;
mod routes;
mod state;

use error::ApiError;
use state::AppState;

fn url_host(origin: &str) -> Result<&str, ()> {
    let rest = origin
        .strip_prefix("https://")
        .or_else(|| origin.strip_prefix("http://"))
        .ok_or(())?;
    let host_port = rest.split('/').next().ok_or(())?;
    let host = host_port.split(':').next().ok_or(())?;
    if host.is_empty() {
        Err(())
    } else {
        Ok(host)
    }
}

#[actix_web::main]
async fn main() -> anyhow::Result<()> {
    dotenvy::dotenv().ok();
    env_logger::init_from_env(env_logger::Env::default().default_filter_or("info"));

    let cfg = config::Config::from_env().context("loading config")?;
    let db = db::connect(&cfg.database_url, cfg.db_conns).await?;

    let redis = match &cfg.redis_url {
        Some(url) => {
            let connect = async {
                let client = redis::Client::open(url.clone())?;
                client.get_connection_manager().await
            };
            match tokio::time::timeout(std::time::Duration::from_secs(5), connect).await {
                Ok(Ok(conn)) => Some(conn),
                Ok(Err(err)) => {
                    if cfg.redis_required {
                        return Err(err).context("connecting to Redis (required)");
                    }
                    log::warn!("redis unavailable, continuing without it: {err}");
                    None
                }
                Err(_elapsed) => {
                    if cfg.redis_required {
                        return Err(anyhow::anyhow!("connecting to Redis (required): timed out"));
                    }
                    log::warn!("redis unavailable (connect timed out), continuing without it");
                    None
                }
            }
        }
        None => None,
    };

    // Media files live in object storage (Neon S3) — no local upload dirs.

    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(15))
        .user_agent("ghassanstore-api/1.0")
        .build()
        .context("building HTTP client")?;

    let bind_addr = cfg.bind_addr.clone();
    let workers = if cfg.workers > 0 {
        cfg.workers
    } else {
        std::thread::available_parallelism().map_or(2, |n| n.get())
    };
    log::info!("starting GhassanStore API on {bind_addr} with {workers} workers");

    let data = web::Data::new(AppState {
        db,
        redis,
        cfg,
        http,
        ws_senders: Arc::new(Mutex::new(HashMap::new())),
        paypal_token: Arc::new(Mutex::new(None)),
        fcm_token: Arc::new(Mutex::new(None)),
        fcm_sa: Arc::new(Mutex::new(None)),
        rl_fallback: Arc::new(Mutex::new(HashMap::new())),
        instance_id: uuid::Uuid::new_v4().simple().to_string(),
    });

    // Cross-instance WebSocket fan-out over Redis pub/sub. No-op when Redis
    // is not configured (single-instance deployments keep working locally).
    tokio::spawn(crate::routes::chat_ws::run_fanout_subscriber(data.get_ref().clone()));

    // Periodic maintenance: expire subscriptions, clean refresh tokens,
    // reconcile denormalized counters. The DB-side claim guards make this
    // safe even if several processes run it.
    {
        let maint_state = data.clone();
        tokio::spawn(async move {
            let mut tick = tokio::time::interval(Duration::from_secs(60));
            tick.tick().await;
            loop {
                tick.tick().await;
                match sqlx::query_as::<_, (String, i64, String)>(
                    "SELECT job, rows_affected, outcome FROM run_due_maintenance_jobs()",
                )
                .fetch_all(&maint_state.db)
                .await
                {
                    Ok(rows) => {
                        for (job, n, outcome) in rows {
                            log::info!("maintenance {job}: {outcome} ({n} rows)");
                        }
                    }
                    Err(e) => log::warn!("maintenance jobs failed: {e}"),
                }
                let purged = crate::routes::media::purge_deleted_media(&maint_state).await;
                if purged > 0 {
                    log::info!("maintenance purge_deleted_media: {purged} objects purged");
                }
            }
        });
    }

    HttpServer::new(move || {
        let cors_origin = data.cfg.cors_origin.clone();
        let is_prod = std::env::var("DEPLOY_ENV")
            .map(|v| v.eq_ignore_ascii_case("prod") || v.eq_ignore_ascii_case("production"))
            .unwrap_or(false);
        let cors = Cors::default()
            .allowed_origin_fn(move |origin, _req| {
                let origin = origin.to_str().unwrap_or_default();
                let exact_match = origin == cors_origin
                    || origin == "https://ghassanstore.ma"
                    || origin == "https://www.ghassanstore.ma"
                    || (origin.starts_with("https://") && origin.ends_with(".ghassanstore.ma"));
                if exact_match {
                    return true;
                }
                if !is_prod {
                    if let Ok(parsed) = url_host(origin) {
                        return parsed == "localhost"
                            || parsed == "127.0.0.1"
                            || parsed.ends_with(".ngrok-free.dev")
                            || parsed.ends_with(".ngrok-free.app")
                            || parsed.ends_with(".trycloudflare.com");
                    }
                }
                false
            })
            .allowed_methods(vec!["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"])
            .allowed_headers(vec![
                actix_web::http::header::AUTHORIZATION,
                actix_web::http::header::CONTENT_TYPE,
                actix_web::http::header::ACCEPT,
                actix_web::http::header::HeaderName::from_static("x-request-id"),
                actix_web::http::header::HeaderName::from_static("idempotency-key"),
            ])
            .expose_headers(vec![
                actix_web::http::header::HeaderName::from_static("x-next-cursor"),
                actix_web::http::header::HeaderName::from_static("x-has-more"),
                actix_web::http::header::HeaderName::from_static("x-total-count"),
                actix_web::http::header::HeaderName::from_static("x-prefetch-next"),
            ])
            .max_age(3600);

        App::new()
            .app_data(data.clone())
            .app_data(web::PayloadConfig::new(17 * 1024 * 1024))
            .app_data(
                web::JsonConfig::default()
                    .limit(512 * 1024)
                    .error_handler(|_err, _req| {
                        actix_web::error::InternalError::new(
                            ApiError::BadRequest("invalid_json".to_string()),
                            actix_web::http::StatusCode::BAD_REQUEST,
                        )
                        .into()
                    }),
            )
            .app_data(
                web::PathConfig::default().error_handler(|_err, _req| {
                    actix_web::error::InternalError::new(
                        ApiError::BadRequest("invalid_id".to_string()),
                        actix_web::http::StatusCode::BAD_REQUEST,
                    )
                    .into()
                }),
            )
            .app_data(
                web::QueryConfig::default().error_handler(|_err, _req| {
                    actix_web::error::InternalError::new(
                        ApiError::BadRequest("invalid_query".to_string()),
                        actix_web::http::StatusCode::BAD_REQUEST,
                    )
                    .into()
                }),
            )
            .wrap(middleware::Logger::default())
            .wrap(middleware::Compress::default())
            .wrap(middleware::DefaultHeaders::new()
                .add(("X-Content-Type-Options", "nosniff"))
                .add(("X-Frame-Options", "DENY"))
                .add(("Referrer-Policy", "no-referrer")))
            .wrap(cors)
            .configure(routes::health::router)
            .configure(routes::auth::router)
            .configure(routes::products::router)
            .configure(routes::reels::router)
            .configure(routes::orders::router)
            .configure(routes::conversations::router)
            .configure(routes::chat_ws::router)
            .configure(routes::media::router)
            .configure(routes::payments::router)
            .configure(routes::calls::router)
            .configure(routes::social::router)
            .configure(routes::admin::router)
            .configure(routes::ai::router)
    })
    .workers(workers)
    .keep_alive(Duration::from_secs(30))
    .bind(&bind_addr)
    .with_context(|| format!("binding {bind_addr}"))?
    .run()
    .await?;

    Ok(())
}
