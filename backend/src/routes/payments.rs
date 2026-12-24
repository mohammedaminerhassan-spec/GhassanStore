use std::time::Instant;

use actix_web::{web, HttpRequest, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{check_rate_limit, require_active, AuthUser};
use crate::error::{bad_request, ApiError, ApiResult};
use crate::state::AppState;

fn plans(state: &AppState) -> Value {
    json!({"plans": [
        {
            "id": "monthly",
            "name": "Monthly",
            "price": state.cfg.paypal_monthly_amount.parse::<f64>().unwrap_or(0.0),
            "currency": state.cfg.paypal_currency,
            "interval": "month",
            "features": [],
        },
        {
            "id": "yearly",
            "name": "Yearly",
            "price": state.cfg.paypal_yearly_amount.parse::<f64>().unwrap_or(0.0),
            "currency": state.cfg.paypal_currency,
            "interval": "year",
            "features": [],
        },
    ]})
}

pub async fn list_plans(state: web::Data<AppState>) -> ApiResult<HttpResponse> {
    Ok(HttpResponse::Ok().json(plans(&state)))
}

fn canonical_plan_id(plan_id: &str) -> &'static str {
    match plan_id {
        "monthly" | "premium_monthly" => "monthly",
        "yearly" | "premium_yearly" | "gold_yearly" => "yearly",
        _ => "",
    }
}

fn plan_amount<'a>(state: &'a AppState, plan_id: &str) -> ApiResult<(&'a str, i64)> {
    match canonical_plan_id(plan_id) {
        "monthly" => Ok((state.cfg.paypal_monthly_amount.as_str(), 30)),
        "yearly" => Ok((state.cfg.paypal_yearly_amount.as_str(), 365)),
        _ => Err(bad_request("invalid_plan")),
    }
}

async fn paypal_access_token(state: &AppState) -> ApiResult<String> {
    {
        let cached = state.paypal_token.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((token, expires_at)) = &*cached {
            if Instant::now() < *expires_at {
                return Ok(token.clone());
            }
        }
    }
    let client_id = state
        .cfg
        .paypal_client_id
        .clone()
        .ok_or_else(|| ApiError::BadGateway("paypal_not_configured".to_string()))?;
    let secret = state
        .cfg
        .paypal_secret
        .clone()
        .ok_or_else(|| ApiError::BadGateway("paypal_not_configured".to_string()))?;
    let resp: Value = state
        .http
        .post(format!("{}/v1/oauth2/token", state.cfg.paypal_base_url()))
        .basic_auth(client_id, Some(secret))
        .form(&[("grant_type", "client_credentials")])
        .send()
        .await
        .map_err(|_| ApiError::BadGateway("paypal_auth_failed".to_string()))?
        .json()
        .await
        .map_err(|_| ApiError::BadGateway("paypal_auth_failed".to_string()))?;
    let token = resp
        .get("access_token")
        .and_then(Value::as_str)
        .ok_or_else(|| ApiError::BadGateway("paypal_auth_failed".to_string()))?
        .to_string();
    let expires_in = resp.get("expires_in").and_then(Value::as_u64).unwrap_or(300);
    let mut cached = state.paypal_token.lock().unwrap_or_else(|e| e.into_inner());
    *cached = Some((
        token.clone(),
        Instant::now() + std::time::Duration::from_secs(expires_in.saturating_sub(30).max(30)),
    ));
    Ok(token)
}

#[derive(Deserialize)]
pub struct CreateOrderRequest {
    pub plan_id: Option<String>,
    #[serde(alias = "planId")]
    pub plan_id_camel: Option<String>,
}

pub async fn create_order(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<CreateOrderRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let raw_plan_id = body
        .plan_id
        .as_deref()
        .or(body.plan_id_camel.as_deref())
        .unwrap_or("monthly")
        .trim();
    let plan_id = canonical_plan_id(raw_plan_id).to_string();
    let (amount, _days) = plan_amount(&state, &plan_id)?;
    let amount = amount.to_string();
    let currency = state.cfg.paypal_currency.clone();
    let payment_id = Uuid::new_v4().to_string();
    let subscription_id = Uuid::new_v4().to_string();

    let (paypal_order_id, approval_url) = if state.cfg.paypal_fake_mode {
        let fake_id = format!("FAKE-{payment_id}");
        let url = format!("https://www.sandbox.paypal.com/checkoutnow?token={fake_id}");
        (fake_id, url)
    } else {
        let token = paypal_access_token(&state).await?;
        let resp: Value = state
            .http
            .post(format!(
                "{}/v2/checkout/orders",
                state.cfg.paypal_base_url()
            ))
            .bearer_auth(token)
            .json(&json!({
                "intent": "CAPTURE",
                "purchase_units": [{
                    "amount": {"currency_code": currency, "value": amount},
                    "custom_id": payment_id,
                }],
            }))
            .send()
            .await
            .map_err(|_| ApiError::BadGateway("paypal_create_failed".to_string()))?
            .json()
            .await
            .map_err(|_| ApiError::BadGateway("paypal_create_failed".to_string()))?;
        let order_id = resp
            .get("id")
            .and_then(Value::as_str)
            .ok_or_else(|| ApiError::BadGateway("paypal_create_failed".to_string()))?
            .to_string();
        let approval_url = resp
            .get("links")
            .and_then(Value::as_array)
            .and_then(|links| {
                links
                    .iter()
                    .find(|l| l.get("rel").and_then(Value::as_str) == Some("approve"))
            })
            .and_then(|l| l.get("href"))
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_string();
        (order_id, approval_url)
    };

    let mut tx = state.db.begin().await?;
    sqlx::query(
        "UPDATE payments SET status='cancelled' WHERE user_id=$1 AND status='pending' \
         AND subscription_id IN (SELECT id FROM subscriptions WHERE user_id=$1 AND status='pending')",
    )
    .bind(&auth.id)
    .execute(&mut *tx)
    .await?;
    sqlx::query("UPDATE subscriptions SET status='cancelled' WHERE user_id=$1 AND status='pending'")
        .bind(&auth.id)
        .execute(&mut *tx)
        .await?;
    sqlx::query(
        "INSERT INTO subscriptions (id, user_id, plan_id, paypal_order_id, status) \
         VALUES ($1,$2,$3,$4,'pending')",
    )
    .bind(&subscription_id)
    .bind(&auth.id)
    .bind(&plan_id)
    .bind(&paypal_order_id)
    .execute(&mut *tx)
    .await?;
    sqlx::query(
        "INSERT INTO payments (id, user_id, subscription_id, amount, currency, provider, status, paypal_order_id) \
         VALUES ($1,$2,$3,$4::numeric,$5,'paypal','pending',$6)",
    )
    .bind(&payment_id)
    .bind(&auth.id)
    .bind(&subscription_id)
    .bind(&amount)
    .bind(&currency)
    .bind(&paypal_order_id)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;

    Ok(HttpResponse::Ok().json(json!({
        "id": paypal_order_id,
        "order_id": paypal_order_id,
        "approval_url": approval_url,
        "payment_id": payment_id,
        "status": "CREATED",
        "fake": state.cfg.paypal_fake_mode,
    })))
}

#[derive(Deserialize)]
pub struct CaptureOrderRequest {
    pub order_id: Option<String>,
    #[serde(alias = "orderId", alias = "paypal_order_id", alias = "paypalOrderId")]
    pub order_id_alias: Option<String>,
}

async fn activate_subscription(
    state: &AppState,
    paypal_order_id: &str,
    paypal_event_id: Option<&str>,
) -> ApiResult<()> {
    let mut tx = state.db.begin().await?;
    let payment: Option<(String, Option<String>, String)> = sqlx::query_as(
        "SELECT user_id, subscription_id, status FROM payments WHERE paypal_order_id = $1 FOR UPDATE",
    )
    .bind(paypal_order_id)
    .fetch_optional(&mut *tx)
    .await?;
    let Some((user_id, subscription_id, payment_status)) = payment else {
        return Err(ApiError::NotFound("payment_not_found".to_string()));
    };
    let subscription_id = subscription_id
        .ok_or_else(|| ApiError::Internal(anyhow::anyhow!("payment has no subscription_id")))?;
    let subscription: Option<(String, String)> = sqlx::query_as(
        "SELECT plan_id, status FROM subscriptions WHERE id = $1 AND user_id = $2 FOR UPDATE",
    )
    .bind(&subscription_id)
    .bind(&user_id)
    .fetch_optional(&mut *tx)
    .await?;
    let Some((plan_id, subscription_status)) = subscription else {
        return Err(ApiError::Internal(anyhow::anyhow!("payment subscription is missing")));
    };

    let subscription_is_live: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM subscriptions WHERE id = $1 AND status = 'active' \
         AND (expires_at IS NULL OR expires_at > NOW()))",
    )
    .bind(&subscription_id)
    .fetch_one(&mut *tx)
    .await?;

    // A duplicate capture/webhook is a no-op only when the subscription is live.
    // A completed payment with a still-pending subscription is repaired (legacy
    // webhook bug); cancelled/expired attempts are never resurrected.
    if payment_status == "completed" && subscription_status == "active" && subscription_is_live {
        sqlx::query("UPDATE merchants SET has_subscription = TRUE WHERE id = $1 AND NOT has_subscription")
            .bind(&user_id)
            .execute(&mut *tx)
            .await?;
        tx.commit().await?;
        return Ok(());
    }
    if subscription_status != "pending" {
        if payment_status == "completed" {
            let active: bool = sqlx::query_scalar(
                "SELECT EXISTS(SELECT 1 FROM subscriptions WHERE user_id = $1 AND status='active' \
                 AND (expires_at IS NULL OR expires_at > NOW()))",
            )
            .bind(&user_id)
            .fetch_one(&mut *tx)
            .await?;
            sqlx::query("UPDATE merchants SET has_subscription = $2 WHERE id = $1")
                .bind(&user_id)
                .bind(active)
                .execute(&mut *tx)
                .await?;
            tx.commit().await?;
            return Ok(());
        }
        return Err(ApiError::Conflict("subscription_not_pending".to_string()));
    }
    if payment_status != "pending" && payment_status != "completed" {
        return Err(ApiError::Conflict("payment_not_payable".to_string()));
    }

    if let Some(event_id) = paypal_event_id {
        sqlx::query(
            "UPDATE payments SET status='completed', paypal_event_id=COALESCE(paypal_event_id,$2) \
             WHERE paypal_order_id=$1",
        )
        .bind(paypal_order_id)
        .bind(event_id)
        .execute(&mut *tx)
        .await?;
    } else {
        sqlx::query("UPDATE payments SET status='completed' WHERE paypal_order_id=$1")
            .bind(paypal_order_id)
            .execute(&mut *tx)
            .await?;
    }

    let days = if plan_id == "yearly" { 365 } else { 30 };
    sqlx::query(
        "UPDATE subscriptions SET status='cancelled' \
         WHERE user_id=$1 AND status='active' AND id<>$2",
    )
    .bind(&user_id)
    .bind(&subscription_id)
    .execute(&mut *tx)
    .await?;
    sqlx::query(
        "UPDATE subscriptions SET status='active', started_at=NOW(), \
         expires_at=NOW()+($2::int * INTERVAL '1 day') WHERE id=$1",
    )
    .bind(&subscription_id)
    .bind(days as i32)
    .execute(&mut *tx)
    .await?;
    sqlx::query("UPDATE merchants SET has_subscription=TRUE WHERE id=$1")
        .bind(&user_id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(())
}

pub async fn capture_order(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<CaptureOrderRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let order_id = body
        .order_id
        .as_deref()
        .or(body.order_id_alias.as_deref())
        .unwrap_or_default()
        .trim()
        .to_string();
    if order_id.is_empty() {
        return Err(bad_request("invalid_order"));
    }
    let owner: Option<String> =
        sqlx::query_scalar("SELECT user_id FROM payments WHERE paypal_order_id = $1")
            .bind(&order_id)
            .fetch_optional(&state.db)
            .await?;
    match owner {
        Some(uid) if uid == auth.id => {}
        Some(_) => return Err(ApiError::Forbidden("forbidden".to_string())),
        None => return Err(ApiError::NotFound("payment_not_found".to_string())),
    }
    let already_completed: bool = sqlx::query_scalar(
        "SELECT status = 'completed' FROM payments WHERE paypal_order_id = $1",
    )
    .bind(&order_id)
    .fetch_optional(&state.db)
    .await?
    .unwrap_or(false);
    if already_completed {
        activate_subscription(&state, &order_id, None).await?;
        return Ok(HttpResponse::Ok().json(json!({"success": true, "status": "completed", "order_id": order_id})));
    }
    if !state.cfg.paypal_fake_mode {
        let token = paypal_access_token(&state).await?;
        let resp: Value = state
            .http
            .post(format!(
                "{}/v2/checkout/orders/{order_id}/capture",
                state.cfg.paypal_base_url()
            ))
            .bearer_auth(token)
            .send()
            .await
            .map_err(|_| ApiError::BadGateway("paypal_capture_failed".to_string()))?
            .json()
            .await
            .map_err(|_| ApiError::BadGateway("paypal_capture_failed".to_string()))?;
        let status = resp.get("status").and_then(Value::as_str).unwrap_or_default();
        if status != "COMPLETED" {
            return Err(ApiError::BadGateway("paypal_capture_failed".to_string()));
        }
    }
    activate_subscription(&state, &order_id, None).await?;
    Ok(HttpResponse::Ok().json(json!({"success": true, "status": "completed", "order_id": order_id})))
}

pub async fn subscription_status(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let row: Option<Value> = sqlx::query_scalar(
        "SELECT row_to_json(s) FROM (SELECT * FROM subscriptions \
         WHERE user_id = $1 AND status = 'active' AND (expires_at IS NULL OR expires_at > NOW()) \
         ORDER BY expires_at DESC NULLS LAST LIMIT 1) s",
    )
    .bind(&auth.id)
    .fetch_optional(&state.db)
    .await?;
    Ok(match row {
        Some(subscription) => HttpResponse::Ok().json(json!({
            "active": true,
            "has_subscription": true,
            "plan_id": subscription.get("plan_id").cloned().unwrap_or_else(|| json!("")),
            "status": subscription.get("status").cloned().unwrap_or_else(|| json!("")),
            "current_period_end": subscription.get("expires_at").cloned().unwrap_or_else(|| json!("")),
            "subscription": subscription,
        })),
        None => HttpResponse::Ok().json(json!({
            "active": false,
            "has_subscription": false,
            "plan_id": "",
            "status": "",
            "current_period_end": "",
            "subscription": Value::Null,
        })),
    })
}

pub async fn cancel_subscription(
    state: web::Data<AppState>,
    auth: AuthUser,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let still_active: bool = sqlx::query_scalar(
        "SELECT EXISTS(SELECT 1 FROM subscriptions WHERE user_id = $1 AND status = 'active' AND (expires_at IS NULL OR expires_at > NOW()))",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    sqlx::query("UPDATE subscriptions SET status = 'cancelled' WHERE user_id = $1 AND status = 'active'")
        .bind(&auth.id)
        .execute(&state.db)
        .await?;
    if still_active {
        sqlx::query("UPDATE merchants SET has_subscription = FALSE WHERE id = $1")
            .bind(&auth.id)
            .execute(&state.db)
            .await?;
    }
    Ok(HttpResponse::Ok().json(json!({"ok": true, "active": false, "has_subscription": false})))
}

pub async fn webhook(
    state: web::Data<AppState>,
    req: HttpRequest,
    body: web::Json<Value>,
) -> ApiResult<HttpResponse> {
    check_rate_limit(&state, "webhook", "paypal", 120, 60).await?;
    if !state.cfg.paypal_fake_mode {
        let webhook_id = state.cfg.paypal_webhook_id.clone().unwrap_or_default();
        if webhook_id.is_empty() {
            return Err(ApiError::BadGateway("webhook_verification_failed".to_string()));
        }
        let header = |name: &str| {
            req.headers()
                .get(name)
                .and_then(|v| v.to_str().ok())
                .unwrap_or_default()
                .to_string()
        };
        let token = paypal_access_token(&state).await?;
        let resp: Value = state
            .http
            .post(format!(
                "{}/v1/notifications/verify-webhook-signature",
                state.cfg.paypal_base_url()
            ))
            .bearer_auth(token)
            .json(&json!({
                "auth_algo": header("paypal-auth-algo"),
                "cert_url": header("paypal-cert-url"),
                "transmission_id": header("paypal-transmission-id"),
                "transmission_sig": header("paypal-transmission-sig"),
                "transmission_time": header("paypal-transmission-time"),
                "webhook_id": webhook_id,
                "webhook_event": body.0,
            }))
            .send()
            .await
            .map_err(|_| ApiError::BadGateway("webhook_verification_failed".to_string()))?
            .json()
            .await
            .map_err(|_| ApiError::BadGateway("webhook_verification_failed".to_string()))?;
        if resp.get("verification_status").and_then(Value::as_str) != Some("SUCCESS") {
            return Err(ApiError::BadGateway("webhook_verification_failed".to_string()));
        }
    }

    let event_id = body.get("id").and_then(Value::as_str).unwrap_or_default();
    let event_type = body.get("event_type").and_then(Value::as_str).unwrap_or_default();
    let paypal_order_id = body
        .get("resource")
        .and_then(|r| r.get("supplementary_data"))
        .and_then(|s| s.get("related_ids"))
        .and_then(|r| r.get("order_id"))
        .and_then(Value::as_str)
        .or_else(|| body.get("resource").and_then(|r| r.get("id")).and_then(Value::as_str))
        .unwrap_or_default()
        .to_string();
    if !event_id.is_empty() && !paypal_order_id.is_empty() {
        // This API creates PayPal Orders (not PayPal Billing Subscriptions).
        // Approval alone is not proof that funds were captured.
        let is_success_event = event_type == "PAYMENT.CAPTURE.COMPLETED";
        let is_negative_event = event_type == "PAYMENT.CAPTURE.DENIED"
            || event_type == "PAYMENT.CAPTURE.REFUNDED"
            || event_type == "PAYMENT.CAPTURE.REVERSED"
            || event_type == "BILLING.SUBSCRIPTION.CANCELLED"
            || event_type == "BILLING.SUBSCRIPTION.SUSPENDED";
        if is_success_event {
            let expected: Option<(f64, String)> = sqlx::query_as(
                "SELECT amount::float8, currency FROM payments WHERE paypal_order_id = $1",
            )
            .bind(&paypal_order_id)
            .fetch_optional(&state.db)
            .await
            .ok()
            .flatten();
            let paid_amount = body
                .get("resource")
                .and_then(|r| r.get("amount"))
                .and_then(|a| a.get("value"))
                .and_then(Value::as_str)
                .and_then(|s| s.parse::<f64>().ok());
            let paid_currency = body
                .get("resource")
                .and_then(|r| r.get("amount"))
                .and_then(|a| a.get("currency_code"))
                .and_then(Value::as_str);
            let amount_ok = match (expected, paid_amount, paid_currency) {
                (Some((exp_amt, exp_cur)), Some(amt), Some(cur)) => {
                    (amt - exp_amt).abs() < 0.01 && cur.eq_ignore_ascii_case(&exp_cur)
                }
                _ => false,
            };
            if amount_ok {
                if let Err(err) = activate_subscription(&state, &paypal_order_id, Some(event_id)).await {
                    log::error!("paypal capture activation failed for order {paypal_order_id}: {err}");
                    return Err(err);
                }
            } else {
                log::warn!("paypal webhook amount/currency mismatch for order {paypal_order_id}");
            }
        } else if is_negative_event {
            let mut tx = state.db.begin().await?;
            let row: Option<(String, Option<String>)> = sqlx::query_as(
                "UPDATE payments SET status = $3, paypal_event_id = COALESCE(paypal_event_id, $2) \
                 WHERE paypal_order_id = $1 AND status IN ('pending', 'completed') \
                 RETURNING user_id, subscription_id",
            )
            .bind(&paypal_order_id)
            .bind(event_id)
            .bind(if event_type == "PAYMENT.CAPTURE.REFUNDED" || event_type == "PAYMENT.CAPTURE.REVERSED" {
                "refunded"
            } else {
                "failed"
            })
            .fetch_optional(&mut *tx)
            .await
            .ok()
            .flatten();
            if let Some((user_id, sub_id)) = row {
                if let Some(sub_id) = sub_id {
                    let _ = sqlx::query("UPDATE subscriptions SET status = 'cancelled' WHERE id = $1 AND status = 'active'")
                        .bind(&sub_id)
                        .execute(&mut *tx)
                        .await;
                }
                let has_other_active: bool = sqlx::query_scalar(
                    "SELECT EXISTS(SELECT 1 FROM subscriptions WHERE user_id = $1 AND status = 'active' AND (expires_at IS NULL OR expires_at > NOW()))",
                )
                .bind(&user_id)
                .fetch_one(&mut *tx)
                .await
                .unwrap_or(false);
                if !has_other_active {
                    let _ = sqlx::query("UPDATE merchants SET has_subscription = FALSE WHERE id = $1")
                        .bind(&user_id)
                        .execute(&mut *tx)
                        .await;
                }
            }
            let _ = tx.commit().await;
        }
    }
    Ok(HttpResponse::Ok().json(json!({})))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/payments/plans", web::get().to(list_plans))
        .route("/api/v1/payments/create-order", web::post().to(create_order))
        .route("/api/v1/payments/capture-order", web::post().to(capture_order))
        .route("/api/v1/payments/subscription/status", web::get().to(subscription_status))
        .route("/api/v1/payments/subscription/cancel", web::post().to(cancel_subscription))
        .route("/api/v1/payments/webhook", web::post().to(webhook));
}
