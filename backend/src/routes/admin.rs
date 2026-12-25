use actix_web::{web, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::auth::{require_admin, AuthUser};
use crate::error::ApiResult;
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

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/admin/stats", web::get().to(stats))
        .route("/api/v1/admin/users", web::get().to(users))
        .route("/api/v1/admin/revenue", web::get().to(revenue));
}
