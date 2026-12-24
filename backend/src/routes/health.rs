use std::net::IpAddr;

use actix_web::{web, HttpRequest, HttpResponse};

use crate::state::AppState;

async fn live() -> HttpResponse {
    HttpResponse::Ok().json(serde_json::json!({"status": "ok"}))
}

async fn ready(state: web::Data<AppState>) -> HttpResponse {
    let db_ok = sqlx::query_scalar::<_, i32>("SELECT 1")
        .fetch_one(&state.db)
        .await
        .is_ok();
    let (redis_ok, redis_required) = match &state.redis {
        Some(conn) => {
            let mut conn = conn.clone();
            let ok: bool = redis::cmd("PING")
                .query_async::<String>(&mut conn)
                .await
                .is_ok();
            (ok, state.cfg.redis_required)
        }
        None => (true, state.cfg.redis_required),
    };
    let ready = db_ok && (!redis_required || redis_ok);
    let status = if ready { "ready" } else { "not_ready" };
    HttpResponse::build(if ready {
        actix_web::http::StatusCode::OK
    } else {
        actix_web::http::StatusCode::SERVICE_UNAVAILABLE
    })
    .json(serde_json::json!({
        "status": status,
        "db": db_ok,
        "redis": redis_ok,
        "redis_required": redis_required,
    }))
}

async fn ready_alias(state: web::Data<AppState>) -> HttpResponse {
    ready(state).await
}

fn is_private_or_loopback(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            v4.is_loopback()
                || v4.is_private()
                || v4.octets()[0] == 100 && (v4.octets()[1] & 0xC0) == 0x40
        }
        IpAddr::V6(v6) => v6.is_loopback() || v6.is_unique_local(),
    }
}

async fn metrics(req: HttpRequest, state: web::Data<AppState>) -> HttpResponse {
    let allowed = req
        .peer_addr()
        .map(|addr| is_private_or_loopback(addr.ip()))
        .unwrap_or(false);
    if !allowed {
        return HttpResponse::Forbidden().finish();
    }
    let db_ok = sqlx::query_scalar::<_, i32>("SELECT 1")
        .fetch_one(&state.db)
        .await
        .is_ok();
    let redis_ok = match &state.redis {
        Some(conn) => {
            let mut conn = conn.clone();
            redis::cmd("PING")
                .query_async::<String>(&mut conn)
                .await
                .is_ok()
        }
        None => true,
    };
    let body = format!(
        "# TYPE ghassanstore_up gauge\nghassanstore_up 1\nghassanstore_db_up {}\nghassanstore_redis_up {}\n",
        db_ok as u8, redis_ok as u8
    );
    HttpResponse::Ok()
        .content_type("text/plain; version=0.0.4")
        .body(body)
}

async fn assetlinks(state: web::Data<AppState>) -> HttpResponse {
    let fingerprint = state.cfg.android_sha256_fingerprint.trim();
    if fingerprint.is_empty() {
        return HttpResponse::NotFound().finish();
    }
    HttpResponse::Ok().json(serde_json::json!([{
        "relation": ["delegate_permission/common.handle_all_urls"],
        "target": {
            "namespace": "android_app",
            "package_name": state.cfg.android_package_name,
            "sha256_cert_fingerprints": [fingerprint],
        }
    }]))
}

fn html_escape(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&#39;")
}

fn deep_link_response(target: &str) -> HttpResponse {
    let parts: Vec<&str> = target.split('/').collect();
    let safe = parts.len() == 2 && parts.iter().all(|part| {
        !part.is_empty() && part.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    });
    let target = if safe { target } else { "" };
    let escaped = html_escape(target);
    let html = format!(
        "<!doctype html><html><head><meta charset=\"utf-8\">\
         <title>GhassanStore</title>\
         <meta http-equiv=\"refresh\" content=\"0;url=ghassanstore://{escaped}\">\
         </head><body><a href=\"ghassanstore://{escaped}\">Open in GhassanStore</a></body></html>"
    );
    HttpResponse::Ok().content_type("text/html").body(html)
}

fn is_stored_media_filename(name: &str) -> bool {
    if name.is_empty() || name.contains('/') || name.contains('\\') || name.contains("..") {
        return false;
    }
    let ext = name.rsplit('.').next().unwrap_or_default().to_ascii_lowercase();
    matches!(ext.as_str(), "jpg" | "jpeg" | "png" | "webp" | "gif" | "mp4" | "mov" | "webm" | "mp3" | "m4a" | "wav")
}

fn file_or_deep_link(
    req: &HttpRequest,
    state: &AppState,
    filename: &str,
    folder: &str,
    target: &str,
) -> HttpResponse {
    if is_stored_media_filename(filename) {
        let path = std::path::Path::new(&state.cfg.upload_dir).join(folder).join(filename);
        return match actix_files::NamedFile::open(path) {
            Ok(file) => file.into_response(req),
            Err(_) => HttpResponse::NotFound().finish(),
        };
    }
    deep_link_response(target)
}

async fn deep_link_reel(
    req: HttpRequest,
    state: web::Data<AppState>,
    path: web::Path<String>,
) -> HttpResponse {
    let filename = path.into_inner();
    file_or_deep_link(&req, &state, &filename, "reel", &format!("reel/{filename}"))
}

async fn deep_link_product(
    req: HttpRequest,
    state: web::Data<AppState>,
    path: web::Path<String>,
) -> HttpResponse {
    let filename = path.into_inner();
    file_or_deep_link(&req, &state, &filename, "product", &format!("product/{filename}"))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/health", web::get().to(ready_alias))
        .route("/api/v1/health/live", web::get().to(live))
        .route("/api/v1/health/ready", web::get().to(ready))
        .route("/metrics", web::get().to(metrics))
        .route("/.well-known/assetlinks.json", web::get().to(assetlinks))
        .route("/reel/{id}", web::get().to(deep_link_reel))
        .route("/product/{id}", web::get().to(deep_link_product));
}
