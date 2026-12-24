use actix_web::{web, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::auth::{require_admin, AuthUser};
use crate::error::{ApiError, ApiResult};
use crate::models::merchant_json;
use crate::state::AppState;

#[derive(Deserialize)]
pub struct PeriodParams {
    pub period: Option<String>,
}

fn period_days(period: Option<&str>) -> (String, i64) {
    match period.unwrap_or("day") {
        "week" => ("week".to_string(), 7),
        "month" => ("month".to_string(), 30),
        "year" => ("year".to_string(), 365),
        _ => ("day".to_string(), 1),
    }
}

#[derive(Deserialize)]
pub struct PageParams {
    pub page: Option<i64>,
    pub limit: Option<i64>,
    pub offset: Option<i64>,
}

pub async fn stats(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<PeriodParams>,
) -> ApiResult<HttpResponse> {
    require_admin(&state, &auth.id).await?;
    let (period, days) = period_days(params.period.as_deref());
    let users: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM merchants")
        .fetch_one(&state.db)
        .await?;
    let pending_products: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM products WHERE moderation_status = 'pending' AND NOT is_deleted")
            .fetch_one(&state.db)
            .await?;
    let pending_reels: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM reels WHERE moderation_status = 'pending' AND NOT is_deleted")
            .fetch_one(&state.db)
            .await?;
    let orders: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM orders WHERE created_at >= NOW() - ($1::int * INTERVAL '1 day')",
    )
    .bind(days as i32)
    .fetch_one(&state.db)
    .await?;
    let revenue: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(amount::float8),0) FROM payments \
         WHERE status = 'completed' AND created_at >= NOW() - ($1::int * INTERVAL '1 day')",
    )
    .bind(days as i32)
    .fetch_one(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({
        "period": period,
        "users": users,
        "products_pending": pending_products,
        "reels_pending": pending_reels,
        "orders": orders,
        "revenue": revenue,
    })))
}

pub async fn users(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<PageParams>,
) -> ApiResult<HttpResponse> {
    require_admin(&state, &auth.id).await?;
    let page = params.page.unwrap_or(1).clamp(1, 200);
    let limit = 50;
    let offset = (page - 1) * limit;
    let total: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM merchants")
        .fetch_one(&state.db)
        .await?;
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(m) FROM (SELECT * FROM merchants ORDER BY created_at DESC LIMIT $1 OFFSET $2) m",
    )
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let users: Vec<Value> = rows.iter().map(merchant_json).collect();
    Ok(HttpResponse::Ok().json(json!({
        "users": users,
        "count": total,
        "page": page,
        "limit": limit,
    })))
}

pub async fn revenue(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<PeriodParams>,
) -> ApiResult<HttpResponse> {
    require_admin(&state, &auth.id).await?;
    let (period, days) = period_days(params.period.as_deref());
    let total: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(amount::float8),0) FROM payments WHERE status = 'completed'",
    )
    .fetch_one(&state.db)
    .await?;
    let period_revenue: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(amount::float8),0) FROM payments \
         WHERE status = 'completed' AND created_at >= NOW() - ($1::int * INTERVAL '1 day')",
    )
    .bind(days as i32)
    .fetch_one(&state.db)
    .await?;
    let payments: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM payments WHERE status = 'completed' \
         AND created_at >= NOW() - ($1::int * INTERVAL '1 day')",
    )
    .bind(days as i32)
    .fetch_one(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({
        "period": period,
        "revenue": period_revenue,
        "total_revenue": total,
        "payments": payments,
    })))
}

pub async fn pending_products(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<PageParams>,
) -> ApiResult<HttpResponse> {
    require_admin(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(50).clamp(1, 100);
    let offset = params.offset.unwrap_or(0).clamp(0, 100_000);
    let total: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE moderation_status = 'pending' AND NOT is_deleted",
    )
    .fetch_one(&state.db)
    .await?;
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(p) FROM (SELECT * FROM products \
         WHERE moderation_status = 'pending' AND NOT is_deleted \
         ORDER BY created_at DESC LIMIT $1 OFFSET $2) p",
    )
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let has_more = offset + (rows.len() as i64) < total;
    Ok(HttpResponse::Ok().json(json!({
        "products": rows,
        "count": total,
        "limit": limit,
        "offset": offset,
        "has_more": has_more,
    })))
}

pub async fn pending_reels(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<PageParams>,
) -> ApiResult<HttpResponse> {
    require_admin(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(50).clamp(1, 100);
    let offset = params.offset.unwrap_or(0).clamp(0, 100_000);
    let total: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM reels WHERE moderation_status = 'pending' AND NOT is_deleted",
    )
    .fetch_one(&state.db)
    .await?;
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(r) FROM (SELECT * FROM reels \
         WHERE moderation_status = 'pending' AND NOT is_deleted \
         ORDER BY created_at DESC LIMIT $1 OFFSET $2) r",
    )
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let has_more = offset + (rows.len() as i64) < total;
    Ok(HttpResponse::Ok().json(json!({
        "reels": rows,
        "count": total,
        "limit": limit,
        "offset": offset,
        "has_more": has_more,
    })))
}

async fn moderate(
    state: &AppState,
    auth: &AuthUser,
    table: &str,
    id: &str,
    status: &str,
) -> ApiResult<HttpResponse> {
    require_admin(state, &auth.id).await?;
    let visible = status == "approved";
    let result = match table {
        "products" => sqlx::query(
            "UPDATE products SET moderation_status=$2, is_visible=$3, moderation_claimed_at=NULL WHERE id=$1",
        )
        .bind(id)
        .bind(status)
        .bind(visible)
        .execute(&state.db)
        .await?,
        "reels" => sqlx::query(
            "UPDATE reels SET moderation_status=$2, is_visible=$3, moderation_claimed_at=NULL, moderation_claim_token=NULL WHERE id=$1",
        )
        .bind(id)
        .bind(status)
        .bind(visible)
        .execute(&state.db)
        .await?,
        _ => return Err(ApiError::Internal(anyhow::anyhow!("unsupported moderation target"))),
    };
    if result.rows_affected() == 0 {
        return Err(crate::error::not_found("not_found"));
    }
    Ok(HttpResponse::Ok().json(json!({"ok": true})))
}

pub async fn approve_product(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    moderate(&state, &auth, "products", &path.into_inner(), "approved").await
}

pub async fn reject_product(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    moderate(&state, &auth, "products", &path.into_inner(), "rejected").await
}

pub async fn approve_reel(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    moderate(&state, &auth, "reels", &path.into_inner(), "approved").await
}

pub async fn reject_reel(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    moderate(&state, &auth, "reels", &path.into_inner(), "rejected").await
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/admin/stats", web::get().to(stats))
        .route("/api/v1/admin/users", web::get().to(users))
        .route("/api/v1/admin/revenue", web::get().to(revenue))
        .route("/api/v1/admin/products/pending", web::get().to(pending_products))
        .route("/api/v1/admin/products/{id}/approve", web::post().to(approve_product))
        .route("/api/v1/admin/products/{id}/reject", web::post().to(reject_product))
        .route("/api/v1/admin/reels/pending", web::get().to(pending_reels))
        .route("/api/v1/admin/reels/{id}/approve", web::post().to(approve_reel))
        .route("/api/v1/admin/reels/{id}/reject", web::post().to(reject_reel));
}
