use actix_web::{web, HttpRequest, HttpResponse};
use chrono::{DateTime, Utc};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::state::AppState;

const ORDER_COLUMNS: &str = "o.id, o.buyer_id, o.merchant_id, o.product_id, o.quantity, \
    o.unit_price, o.total_price, o.currency, o.status, o.idempotency_key, o.created_at, o.updated_at";

#[derive(Deserialize)]
pub struct CreateOrderRequest {
    pub product_id: Option<String>,
    #[serde(alias = "productId")]
    pub product_id_camel: Option<String>,
    pub quantity: Option<i64>,
    pub currency: Option<String>,
    pub idempotency_key: Option<String>,
    #[serde(alias = "idempotencyKey")]
    pub idempotency_key_camel: Option<String>,
}

async fn load_order(state: &AppState, id: &str) -> ApiResult<Value> {
    sqlx::query_scalar::<_, Value>(&format!(
        "SELECT row_to_json(o) FROM (SELECT {ORDER_COLUMNS} FROM orders o WHERE o.id = $1) o"
    ))
    .bind(id)
    .fetch_optional(&state.db)
    .await?
    .ok_or_else(|| not_found("order_not_found"))
}

fn party_check(order: &Value, user_id: &str) -> ApiResult<()> {
    let buyer = order.get("buyer_id").and_then(Value::as_str);
    let merchant = order.get("merchant_id").and_then(Value::as_str);
    if buyer == Some(user_id) || merchant == Some(user_id) {
        Ok(())
    } else {
        Err(ApiError::Forbidden("order_not_owned".to_string()))
    }
}

pub async fn create(
    state: web::Data<AppState>,
    auth: AuthUser,
    req: HttpRequest,
    body: web::Json<CreateOrderRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let product_id = body
        .product_id
        .as_deref()
        .or(body.product_id_camel.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    if product_id.is_empty() {
        return Err(bad_request("invalid_product"));
    }
    let quantity = body.quantity.unwrap_or(1).clamp(1, 999);
    let idempotency_key = body
        .idempotency_key
        .clone()
        .or_else(|| body.idempotency_key_camel.clone())
        .or_else(|| {
            req.headers()
                .get("Idempotency-Key")
                .and_then(|v| v.to_str().ok())
                .map(str::to_string)
        })
        .unwrap_or_default();

    if !idempotency_key.is_empty() {
        let existing = sqlx::query_scalar::<_, Value>(&format!(
            "SELECT row_to_json(o) FROM (SELECT {ORDER_COLUMNS} FROM orders o \
             WHERE o.buyer_id = $1 AND o.idempotency_key = $2) o"
        ))
        .bind(&auth.id)
        .bind(&idempotency_key)
        .fetch_optional(&state.db)
        .await?;
        if let Some(order) = existing {
            return Ok(HttpResponse::Ok().json(order));
        }
    }

    let product: Option<(String, f64, String)> = sqlx::query_as(
        "SELECT merchant_id, price::float8, currency FROM products \
         WHERE id = $1 AND NOT is_deleted AND is_visible AND moderation_status = 'approved'",
    )
    .bind(&product_id)
    .fetch_optional(&state.db)
    .await?;
    let Some((merchant_id, unit_price, currency)) = product else {
        return Err(not_found("product_not_found"));
    };
    let currency = body.currency.clone().unwrap_or(currency);
    let total_price = unit_price * quantity as f64;
    let id = Uuid::new_v4().to_string();

    let result = sqlx::query(
        "INSERT INTO orders (id, buyer_id, merchant_id, product_id, quantity, unit_price, \
         total_price, currency, status, idempotency_key) \
         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,'pending',$9)",
    )
    .bind(&id)
    .bind(&auth.id)
    .bind(&merchant_id)
    .bind(&product_id)
    .bind(quantity)
    .bind(unit_price)
    .bind(total_price)
    .bind(&currency)
    .bind(&idempotency_key)
    .execute(&state.db)
    .await;

    match result {
        Ok(_) => {
            let order = load_order(&state, &id).await?;
            Ok(HttpResponse::Ok().json(order))
        }
        Err(sqlx::Error::Database(db_err)) if db_err.is_unique_violation() => {
            // Concurrent duplicate submission: return the original order.
            let existing = sqlx::query_scalar::<_, Value>(&format!(
                "SELECT row_to_json(o) FROM (SELECT {ORDER_COLUMNS} FROM orders o \
                 WHERE o.buyer_id = $1 AND o.idempotency_key = $2) o"
            ))
            .bind(&auth.id)
            .bind(&idempotency_key)
            .fetch_optional(&state.db)
            .await?
            .ok_or_else(|| ApiError::Conflict("payment_conflict".to_string()))?;
            Ok(HttpResponse::Ok().json(existing))
        }
        Err(err) => Err(err.into()),
    }
}

#[derive(Deserialize)]
pub struct ListParams {
    pub role: Option<String>,
    pub limit: Option<i64>,
    pub offset: Option<i64>,
    pub cursor: Option<String>,
}

pub async fn list(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<ListParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(50).clamp(1, 100);
    let as_merchant = params.role.as_deref() == Some("merchant");
    let party_column = if as_merchant { "merchant_id" } else { "buyer_id" };

    // Cursor style ("<iso_created_at>,<id>") preferred; offset is legacy.
    if let Some(cursor) = &params.cursor {
        let (ts_text, cid) = cursor
            .split_once(',')
            .ok_or_else(|| bad_request("invalid_cursor"))?;
        let ts: DateTime<Utc> = ts_text
            .parse()
            .map_err(|_| bad_request("invalid_cursor"))?;
        let rows: Vec<Value> = sqlx::query_scalar(&format!(
            "SELECT row_to_json(o) FROM (SELECT {ORDER_COLUMNS} FROM orders o \
             WHERE o.{party_column} = $1 AND (o.created_at, o.id) < ($2, $3) \
             ORDER BY o.created_at DESC, o.id DESC LIMIT $4) o"
        ))
        .bind(&auth.id)
        .bind(ts)
        .bind(cid)
        .bind(limit + 1)
        .fetch_all(&state.db)
        .await?;
        let has_more = rows.len() as i64 > limit;
        let mut items = rows;
        if has_more {
            items.truncate(limit as usize);
        }
        let next_cursor = if has_more {
            items.last().and_then(|item| {
                let created = item.get("created_at")?.as_str()?;
                let id = item.get("id")?.as_str()?;
                Some(format!("{created},{id}"))
            })
        } else {
            None
        };
        let mut body = json!({"orders": items, "hasMore": has_more});
        if let Some(next) = next_cursor {
            body["nextCursor"] = Value::String(next);
        }
        return Ok(HttpResponse::Ok().json(body));
    }

    let offset = params.offset.unwrap_or(0).clamp(0, 2000);
    let rows: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(o) FROM (SELECT {ORDER_COLUMNS} FROM orders o \
         WHERE o.{party_column} = $1 ORDER BY o.created_at DESC, o.id DESC LIMIT $2 OFFSET $3) o"
    ))
    .bind(&auth.id)
    .bind(limit)
    .bind(offset)
    .fetch_all(&state.db)
    .await?;
    let has_more = rows.len() as i64 == limit;
    let mut response = HttpResponse::Ok();
    response.insert_header(("Deprecation", "true"));
    Ok(response.json(json!({"orders": rows, "hasMore": has_more})))
}

pub async fn detail(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let order = load_order(&state, &path).await?;
    party_check(&order, &auth.id)?;
    Ok(HttpResponse::Ok().json(order))
}

#[derive(Deserialize)]
pub struct StatusBody {
    pub status: String,
}

const ORDER_STATUSES: [&str; 5] = ["pending", "confirmed", "shipped", "delivered", "cancelled"];

pub async fn update_status(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: web::Json<StatusBody>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let status = body.status.trim().to_lowercase();
    if !ORDER_STATUSES.contains(&status.as_str()) {
        return Err(bad_request("invalid_status"));
    }
    let id = path.into_inner();
    let order = load_order(&state, &id).await?;
    party_check(&order, &auth.id)?;
    let is_merchant = order.get("merchant_id").and_then(Value::as_str) == Some(auth.id.as_str());
    if !is_merchant && status != "cancelled" {
        return Err(ApiError::Forbidden("order_not_owned".to_string()));
    }
    sqlx::query("UPDATE orders SET status = $2 WHERE id = $1")
        .bind(&id)
        .bind(&status)
        .execute(&state.db)
        .await?;
    let updated = load_order(&state, &id).await?;
    Ok(HttpResponse::Ok().json(updated))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/orders", web::post().to(create))
        .route("/api/v1/orders", web::get().to(list))
        .route("/api/v1/orders/{id}", web::get().to(detail))
        .route("/api/v1/orders/{id}/status", web::patch().to(update_status))
        .route("/api/v1/orders/{id}/status", web::post().to(update_status));
}
