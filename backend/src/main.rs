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
            match connect.await {
                Ok(conn) => Some(conn),
                Err(err) => {
                    if cfg.redis_required {
                        return Err(err).context("connecting to Redis (required)");
                    }
                    log::warn!("redis unavailable, continuing without it: {err}");
                    None
                }
            }
        }
        None => None,
    };

    for subdir in ["product", "reel", "avatar", "comment", "chat", "private"] {
        let dir = std::path::Path::new(&cfg.upload_dir).join(subdir);
        tokio::fs::create_dir_all(&dir)
            .await
            .with_context(|| format!("creating upload dir {}", dir.display()))?;
    }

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
    });

    HttpServer::new(move || {
        let cors_origin = data.cfg.cors_origin.clone();
        let cors = Cors::default()
            .allowed_origin_fn(move |origin, _req| {
                let origin = origin.to_str().unwrap_or_default();
                origin == cors_origin
                    || origin.ends_with("ghassanstore.ma")
                    || origin.contains("localhost")
                    || origin.contains("ngrok")
                    || origin.contains("trycloudflare")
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
                    .limit(1024 * 1024)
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
    .keep_alive(Duration::from_secs(75))
    .bind(&bind_addr)
    .with_context(|| format!("binding {bind_addr}"))?
    .run()
    .await?;

    Ok(())
}
