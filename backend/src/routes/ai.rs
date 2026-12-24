use actix_web::{web, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{check_rate_limit, require_active, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{decode_cursor_ms_id, encode_cursor_ms_id};
use crate::state::AppState;

const PRODUCT_COLUMNS: &str = "p.id, p.title, p.description, p.category, p.quantity, \
    p.price, p.currency, p.logo_uri, p.images_uris, p.images_uris_json, p.reels_uri, \
    p.merchant_id, p.merchant_name, p.merchant_phone, p.facebook_link, p.instagram_link, \
    p.whatsapp_number, p.likes, p.rating, p.date_added, p.latitude, p.longitude, \
    p.address, p.commercial_zone, p.barcode_value, p.barcode_image_uri, p.barcode_type, \
    p.is_visible, p.moderation_status, p.created_at, p.updated_at";

async fn quota(state: &AppState, user_id: &str) -> ApiResult<()> {
    if state.cfg.ai_quota_per_day <= 0 {
        return Ok(());
    }
    let day = chrono::Utc::now().format("%Y%m%d");
    check_rate_limit(
        state,
        "aiquota",
        &format!("{user_id}:{day}"),
        state.cfg.ai_quota_per_day,
        86_400,
    )
    .await
    .map_err(|_| ApiError::RateLimited("ai_quota_exceeded".to_string()))
}

async fn llm_chat(state: &AppState, system: &str, user: &str) -> ApiResult<String> {
    let Some(api_key) = &state.cfg.nvidia_api_key else {
        return Err(ApiError::NotImplemented("llm_not_configured".to_string()));
    };
    let http_resp = state
        .http
        .post(format!("{}/v1/chat/completions", state.cfg.nvidia_base_url))
        .bearer_auth(api_key)
        .json(&json!({
            "model": state.cfg.nvidia_chat_model,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
            "max_tokens": 1024,
            "temperature": 0.2,
        }))
        .send()
        .await
        .map_err(|_| ApiError::BadGateway("llm_upstream_error".to_string()))?;
    if !http_resp.status().is_success() {
        log::warn!("llm upstream returned status={}", http_resp.status());
        return Err(ApiError::BadGateway("llm_upstream_error".to_string()));
    }
    let resp: Value = http_resp
        .json()
        .await
        .map_err(|_| ApiError::BadGateway("llm_upstream_error".to_string()))?;
    let content = resp["choices"][0]["message"]["content"]
        .as_str()
        .or_else(|| resp["choices"][0]["message"]["reasoning_content"].as_str())
        .ok_or_else(|| ApiError::BadGateway("llm_upstream_error".to_string()))?;
    Ok(content.to_string())
}

fn parse_llm_json(text: &str) -> Value {
    if let Ok(value) = serde_json::from_str::<Value>(text) {
        return value;
    }
    if let Some(start) = text.find('{') {
        if let Ok(value) = serde_json::from_str::<Value>(&text[start..]) {
            return value;
        }
    }
    json!({"analysis": text})
}

#[derive(Deserialize)]
pub struct AnalyzeRequest {
    pub title: Option<String>,
    pub description: Option<String>,
    pub category: Option<String>,
    pub price: Option<f64>,
}

pub async fn analyze_product(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<AnalyzeRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    let prompt = format!(
        "Analyze this marketplace product and reply with JSON only: \
         {{\"score\":0-100,\"suggestions\":[\"...\"]}}.\nTitle: {}\nDescription: {}\nCategory: {}\nPrice: {:?}",
        body.title.as_deref().unwrap_or_default(),
        body.description.as_deref().unwrap_or_default(),
        body.category.as_deref().unwrap_or_default(),
        body.price
    );
    let text = llm_chat(
        &state,
        "You are a marketplace listing analyst. Reply with JSON only.",
        &prompt,
    )
    .await?;
    Ok(HttpResponse::Ok().json(parse_llm_json(&text)))
}

pub async fn product_score(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let product_id = path.into_inner();
    let row: Option<(String, i64, f32)> = sqlx::query_as(
        "SELECT merchant_id, likes, rating FROM products WHERE id = $1",
    )
    .bind(&product_id)
    .fetch_optional(&state.db)
    .await?;
    let Some((merchant_id, likes, rating)) = row else {
        return Err(not_found("product_not_found"));
    };
    if merchant_id != auth.id {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    let score = (likes as f64 * 2.0 + rating as f64 * 20.0).round().clamp(0.0, 100.0);
    Ok(HttpResponse::Ok().json(json!({
        "product_id": product_id,
        "score": score,
        "likes": likes,
        "rating": rating,
    })))
}

#[derive(Deserialize)]
pub struct RankedRequest {
    pub page: Option<i64>,
    pub page_size: Option<i64>,
    #[serde(alias = "pageSize")]
    pub page_size_camel: Option<i64>,
    pub candidates: Option<Vec<String>>,
}

pub async fn feed_ranked(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<RankedRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    let page = body.page.unwrap_or(0).max(0);
    let page_size = body.page_size.or(body.page_size_camel).unwrap_or(20).clamp(1, 50);
    let candidates: Option<&[String]> = body
        .candidates
        .as_deref()
        .filter(|list| !list.is_empty());
    let total: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE NOT is_deleted AND is_visible \
         AND moderation_status = 'approved' AND ($1::text[] IS NULL OR id = ANY($1))",
    )
    .bind(candidates)
    .fetch_one(&state.db)
    .await?;
    let items: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
         WHERE NOT p.is_deleted AND p.is_visible AND p.moderation_status = 'approved' \
         AND ($1::text[] IS NULL OR p.id = ANY($1)) \
         ORDER BY (p.likes * 3 + p.rating * 10) DESC, p.date_added DESC LIMIT $2 OFFSET $3) p"
    ))
    .bind(candidates)
    .bind(page_size)
    .bind(page * page_size)
    .fetch_all(&state.db)
    .await?;
    let has_next = (page + 1) * page_size < total;
    Ok(HttpResponse::Ok().json(json!({
        "section": "ranked",
        "page": page,
        "items": items,
        "total": total,
        "has_next_page": has_next,
    })))
}

#[derive(Deserialize)]
pub struct SignalRequest {
    #[serde(alias = "type", alias = "event_type", alias = "eventType")]
    pub event_type: Option<String>,
    pub product_id: Option<String>,
    #[serde(alias = "productId")]
    pub product_id_camel: Option<String>,
    pub query: Option<String>,
    pub results_count: Option<i64>,
    #[serde(alias = "resultsCount")]
    pub results_count_camel: Option<i64>,
    pub session_id: Option<String>,
    #[serde(alias = "sessionId")]
    pub session_id_camel: Option<String>,
}

async fn record_event(state: &AppState, user_id: &str, body: &SignalRequest) {
    let product_id = body
        .product_id
        .as_deref()
        .or(body.product_id_camel.as_deref())
        .filter(|s| !s.is_empty());
    let product_ok = match product_id {
        Some(pid) => {
            sqlx::query_scalar::<_, bool>("SELECT EXISTS(SELECT 1 FROM products WHERE id = $1)")
                .bind(pid)
                .fetch_optional(&state.db)
                .await
                .ok()
                .flatten()
                .unwrap_or(false)
        }
        None => true,
    };
    let _ = sqlx::query(
        "INSERT INTO analytics_events (id, event_type, product_id, user_id, query, results_count, session_id) \
         VALUES ($1,$2,$3,$4,$5,$6,$7)",
    )
    .bind(Uuid::new_v4().to_string())
    .bind(body.event_type.as_deref().unwrap_or("signal"))
    .bind(if product_ok { product_id } else { None })
    .bind(user_id)
    .bind(body.query.as_deref().unwrap_or_default())
    .bind(body.results_count.or(body.results_count_camel).unwrap_or(0))
    .bind(
        body.session_id
            .as_deref()
            .or(body.session_id_camel.as_deref())
            .unwrap_or_default(),
    )
    .execute(&state.db)
    .await;
}

pub async fn feed_signal(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<SignalRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    record_event(&state, &auth.id, &body).await;
    Ok(HttpResponse::Ok().json(json!({"ok": true})))
}

#[derive(Deserialize)]
pub struct SearchRequest {
    pub query: Option<String>,
    pub page: Option<i64>,
    pub page_size: Option<i64>,
    #[serde(alias = "pageSize")]
    pub page_size_camel: Option<i64>,
    pub cursor: Option<String>,
    pub category: Option<String>,
    pub min_price: Option<f64>,
    #[serde(alias = "minPrice")]
    pub min_price_camel: Option<f64>,
    pub max_price: Option<f64>,
    #[serde(alias = "maxPrice")]
    pub max_price_camel: Option<f64>,
}

pub async fn search(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<SearchRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let page_size = body.page_size.or(body.page_size_camel).unwrap_or(20).clamp(1, 50);
    let query_text = body.query.as_deref().unwrap_or_default().trim().to_string();
    let min_price = body.min_price.or(body.min_price_camel);
    let max_price = body.max_price.or(body.max_price_camel);
    let cursor = body.cursor.as_deref().and_then(decode_cursor_ms_id);
    let page = body.page.unwrap_or(0).max(0);

    let (rows, has_next) = if let Some((cms, cid)) = &cursor {
        let rows: Vec<Value> = sqlx::query_scalar(&format!(
            "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
             WHERE NOT p.is_deleted AND p.is_visible AND p.moderation_status = 'approved' \
             AND ($1::text IS NULL OR p.category = $1) \
             AND ($2::float8 IS NULL OR p.price >= $2) \
             AND ($3::float8 IS NULL OR p.price <= $3) \
             AND ($4 = '' OR p.search_vector @@ plainto_tsquery('simple', $4) \
                  OR p.title ILIKE '%' || $4 || '%' OR p.description ILIKE '%' || $4 || '%') \
             AND (p.date_added, p.id) < ($5, $6) \
             ORDER BY p.date_added DESC, p.id DESC LIMIT $7) p"
        ))
        .bind(&body.category)
        .bind(min_price)
        .bind(max_price)
        .bind(&query_text)
        .bind(cms)
        .bind(cid)
        .bind(page_size + 1)
        .fetch_all(&state.db)
        .await?;
        let has_next = rows.len() as i64 > page_size;
        (rows, has_next)
    } else {
        let rows: Vec<Value> = sqlx::query_scalar(&format!(
            "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
             WHERE NOT p.is_deleted AND p.is_visible AND p.moderation_status = 'approved' \
             AND ($1::text IS NULL OR p.category = $1) \
             AND ($2::float8 IS NULL OR p.price >= $2) \
             AND ($3::float8 IS NULL OR p.price <= $3) \
             AND ($4 = '' OR p.search_vector @@ plainto_tsquery('simple', $4) \
                  OR p.title ILIKE '%' || $4 || '%' OR p.description ILIKE '%' || $4 || '%') \
             ORDER BY p.date_added DESC, p.id DESC LIMIT $5 OFFSET $6) p"
        ))
        .bind(&body.category)
        .bind(min_price)
        .bind(max_price)
        .bind(&query_text)
        .bind(page_size + 1)
        .bind(page * page_size)
        .fetch_all(&state.db)
        .await?;
        let has_next = rows.len() as i64 > page_size;
        (rows, has_next)
    };

    let mut items = rows;
    if has_next {
        items.truncate(page_size as usize);
    }
    let mut response = HttpResponse::Ok();
    if has_next {
        if let Some(last) = items.last() {
            if let (Some(ms), Some(id)) = (
                last.get("date_added").and_then(Value::as_i64),
                last.get("id").and_then(Value::as_str),
            ) {
                response.insert_header(("X-Next-Cursor", encode_cursor_ms_id(ms, id)));
            }
        }
    }
    record_event(
        &state,
        &auth.id,
        &SignalRequest {
            event_type: Some("search".to_string()),
            product_id: None,
            product_id_camel: None,
            query: Some(query_text.clone()),
            results_count: Some(items.len() as i64),
            results_count_camel: None,
            session_id: None,
            session_id_camel: None,
        },
    )
    .await;
    Ok(response.json(json!({
        "items": items,
        "page": page,
        "page_size": page_size,
        "has_next_page": has_next,
    })))
}

#[derive(Deserialize)]
pub struct AutocompleteParams {
    pub q: Option<String>,
    pub limit: Option<i64>,
}

pub async fn autocomplete(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<AutocompleteParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(5).clamp(1, 10);
    let q = params.q.as_deref().unwrap_or_default().trim();
    if q.is_empty() {
        return Ok(HttpResponse::Ok().json(Vec::<Value>::new()));
    }
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(t) FROM (SELECT id, title FROM products \
         WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved' \
           AND (title ILIKE '%' || $1 || '%' OR search_vector @@ plainto_tsquery('simple', $1)) \
         ORDER BY date_added DESC LIMIT $2) t",
    )
    .bind(q)
    .bind(limit)
    .fetch_all(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(rows))
}

#[derive(Deserialize)]
pub struct LimitParams {
    pub limit: Option<i64>,
}

pub async fn trending(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<LimitParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let limit = params.limit.unwrap_or(10).clamp(1, 20);
    let rows: Vec<Value> = sqlx::query_scalar(
        "SELECT row_to_json(t) FROM (SELECT category, COUNT(*)::bigint AS count FROM products \
         WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved' \
         GROUP BY category ORDER BY COUNT(*) DESC LIMIT $1) t",
    )
    .bind(limit)
    .fetch_all(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(rows))
}

#[derive(Deserialize)]
pub struct RecommendationsRequest {
    pub limit_per_section: Option<i64>,
    #[serde(alias = "limitPerSection")]
    pub limit_per_section_camel: Option<i64>,
    pub category_interests: Option<Vec<String>>,
    #[serde(alias = "categoryInterests")]
    pub category_interests_camel: Option<Vec<String>>,
}

pub async fn recommendations(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<RecommendationsRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    let per_section = body
        .limit_per_section
        .or(body.limit_per_section_camel)
        .unwrap_or(10)
        .clamp(1, 50);
    let interests = body
        .category_interests
        .clone()
        .or_else(|| body.category_interests_camel.clone())
        .unwrap_or_default();
    let mut sections = Vec::new();
    for category in &interests {
        let items: Vec<Value> = sqlx::query_scalar(&format!(
            "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
             WHERE NOT p.is_deleted AND p.is_visible AND p.moderation_status = 'approved' \
               AND p.category = $1 \
             ORDER BY (p.likes * 3 + p.rating * 10) DESC, p.date_added DESC LIMIT $2) p"
        ))
        .bind(category)
        .bind(per_section)
        .fetch_all(&state.db)
        .await?;
        sections.push(json!({"title": category, "category": category, "items": items}));
    }
    let popular: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
         WHERE NOT p.is_deleted AND p.is_visible AND p.moderation_status = 'approved' \
         ORDER BY (p.likes * 3 + p.rating * 10) DESC, p.date_added DESC LIMIT $1) p"
    ))
    .bind(per_section)
    .fetch_all(&state.db)
    .await?;
    sections.push(json!({"title": "popular", "category": Value::Null, "items": popular}));
    Ok(HttpResponse::Ok().json(json!({"sections": sections})))
}

#[derive(Deserialize)]
pub struct ReportParams {
    #[serde(rename = "type")]
    pub report_type: Option<String>,
}

pub async fn seller_report(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<ReportParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let days: i32 = match params.report_type.as_deref().unwrap_or("DAILY") {
        "WEEKLY" => 7,
        "MONTHLY" => 30,
        _ => 1,
    };
    let products: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE merchant_id = $1 AND NOT is_deleted",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    let orders: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM orders WHERE merchant_id = $1 \
         AND created_at >= NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let revenue: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(total_price),0) FROM orders WHERE merchant_id = $1 \
         AND status IN ('shipped','delivered','confirmed') \
         AND created_at >= NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    Ok(HttpResponse::Ok().json(json!({
        "type": params.report_type.as_deref().unwrap_or("DAILY"),
        "products": products,
        "orders": orders,
        "revenue": revenue,
        "currency": "MAD",
    })))
}

pub async fn track_event(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<SignalRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    record_event(&state, &auth.id, &body).await;
    Ok(HttpResponse::Ok().json(json!({"ok": true})))
}

#[derive(Deserialize)]
pub struct PriceRangeRequest {
    pub category: Option<String>,
    pub title: Option<String>,
    pub description: Option<String>,
}

pub async fn price_range(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<PriceRangeRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let row: Option<(Option<f64>, Option<f64>, Option<f64>, i64)> = sqlx::query_as(
        "SELECT MIN(price::float8), MAX(price::float8), AVG(price::float8), COUNT(*) \
         FROM products WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved' \
           AND ($1::text IS NULL OR category = $1)",
    )
    .bind(&body.category)
    .fetch_optional(&state.db)
    .await?;
    let (min, max, avg, count) = row.unwrap_or((None, None, None, 0));
    Ok(HttpResponse::Ok().json(json!({
        "category": body.category,
        "min_price": min,
        "max_price": max,
        "avg_price": avg,
        "count": count,
        "price_range": format!("{:.0} - {:.0} MAD", min.unwrap_or(0.0), max.unwrap_or(0.0)),
        "advice": if count > 0 {
            format!("بناءً على {count} منتج مشابه في نفس الفئة")
        } else {
            "لا توجد بيانات سوق كافية لهذه الفئة بعد".to_string()
        },
    })))
}

#[derive(Deserialize)]
pub struct ModerationParams {
    pub text: Option<String>,
    pub content: Option<String>,
    pub query: Option<String>,
    pub title: Option<String>,
    pub description: Option<String>,
    pub category: Option<String>,
}

const BLOCKED_TERMS: [&str; 13] = [
    "free money",
    "crypto giveaway",
    "casino bonus",
    "viagra",
    "click here to win",
    "work from home earn",
    "فلوس مجانية",
    "هدية كريبتو مجانية",
    "كازينو بونص",
    "اربح المال من المنزل",
    "اضغط هنا لتربح",
    "هدايا مجانية فورية",
    "ربح سريع مضمون",
];

fn moderation_verdict(text: &str) -> Value {
    let lower = text.to_lowercase();
    let blocked = BLOCKED_TERMS.iter().any(|term| lower.contains(term));
    if blocked {
        json!({
            "allowed": false, "action": "block", "reason": "blocked_term",
            "is_safe": false, "evaluated": true, "verdict": "blocked",
            "violations": ["blocked_term"],
        })
    } else {
        json!({
            "allowed": true, "action": "allow", "reason": "",
            "is_safe": true, "evaluated": true, "verdict": "approved",
            "violations": [],
        })
    }
}

pub async fn moderation_check(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<ModerationParams>,
    body: Option<web::Json<Value>>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    // Mobile clients send title/description/category/video_url fields; scan
    // every known text-bearing key so the gate actually evaluates them.
    let mut parts: Vec<String> = Vec::new();
    for value in [
        params.text.as_deref(),
        params.content.as_deref(),
        params.query.as_deref(),
        params.title.as_deref(),
        params.description.as_deref(),
        params.category.as_deref(),
    ]
    .into_iter()
    .flatten()
    {
        if !value.trim().is_empty() {
            parts.push(value.to_string());
        }
    }
    if let Some(value) = &body {
        for key in ["text", "content", "query", "title", "description", "category", "video_url"] {
            if let Some(s) = value.get(key).and_then(Value::as_str) {
                if !s.trim().is_empty() {
                    parts.push(s.to_string());
                }
            }
        }
    }
    let text = parts.join(" ");
    Ok(HttpResponse::Ok().json(moderation_verdict(&text)))
}

#[derive(Deserialize)]
pub struct ChatRequest {
    pub message: Option<String>,
    pub text: Option<String>,
}

pub async fn salescoach_chat(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<ChatRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    let message = body
        .message
        .clone()
        .or_else(|| body.text.clone())
        .unwrap_or_default();
    if message.trim().is_empty() {
        return Err(bad_request("invalid_message"));
    }
    let reply = llm_chat(
        &state,
        "You are a concise marketplace sales coach. Give practical selling advice.",
        &message,
    )
    .await?;
    Ok(HttpResponse::Ok().json(json!({"reply": reply, "response": reply})))
}

#[derive(Deserialize)]
pub struct AnalyzeImagesRequest {
    pub image_urls: Option<Vec<String>>,
    #[serde(alias = "imageUrls", alias = "images", alias = "urls")]
    pub image_urls_alias: Option<Vec<String>>,
}

pub async fn analyze_images(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<AnalyzeImagesRequest>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    quota(&state, &auth.id).await?;
    let urls = body
        .image_urls
        .clone()
        .or_else(|| body.image_urls_alias.clone())
        .unwrap_or_default();
    if urls.is_empty() {
        return Err(bad_request("invalid_images"));
    }
    let prompt = format!(
        "Describe these product images for moderation and listing quality. Reply with JSON only: \
         {{\"safe\":bool,\"quality\":0-100,\"notes\":[\"...\"]}}.\nURLs: {}",
        urls.join(", ")
    );
    let text = llm_chat(
        &state,
        "You are an image moderation analyst. Reply with JSON only.",
        &prompt,
    )
    .await?;
    Ok(HttpResponse::Ok().json(parse_llm_json(&text)))
}

#[derive(Deserialize)]
pub struct OverviewParams {
    pub period: Option<String>,
}

pub async fn analytics_overview(
    state: web::Data<AppState>,
    auth: AuthUser,
    params: web::Query<OverviewParams>,
) -> ApiResult<HttpResponse> {
    require_active(&state, &auth.id).await?;
    let period = params.period.as_deref().unwrap_or("day").to_string();
    let days: i32 = match period.as_str() {
        "week" => 7,
        "month" => 30,
        "year" => 365,
        _ => 1,
    };
    let products: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE merchant_id = $1 AND NOT is_deleted",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    let active_products: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE merchant_id = $1 AND NOT is_deleted \
         AND is_visible AND moderation_status = 'approved'",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    let new_products: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM products WHERE merchant_id = $1 AND NOT is_deleted \
         AND created_at >= NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let orders: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM orders WHERE merchant_id = $1 \
         AND created_at >= NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let revenue: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(total_price),0) FROM orders WHERE merchant_id = $1 \
         AND status IN ('shipped','delivered','confirmed') \
         AND created_at >= NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let views: i64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(views_count),0) FROM reels WHERE merchant_id = $1 AND NOT is_deleted",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    let favorites: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM reel_likes l JOIN reels r ON r.id = l.reel_id WHERE r.merchant_id = $1",
    )
    .bind(&auth.id)
    .fetch_one(&state.db)
    .await?;
    let prev_orders: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM orders WHERE merchant_id = $1 \
         AND created_at >= NOW() - (($2 * 2)::int * INTERVAL '1 day') \
         AND created_at < NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let prev_revenue: f64 = sqlx::query_scalar(
        "SELECT COALESCE(SUM(total_price),0) FROM orders WHERE merchant_id = $1 \
         AND status IN ('shipped','delivered','confirmed') \
         AND created_at >= NOW() - (($2 * 2)::int * INTERVAL '1 day') \
         AND created_at < NOW() - ($2::int * INTERVAL '1 day')",
    )
    .bind(&auth.id)
    .bind(days)
    .fetch_one(&state.db)
    .await?;
    let growth_pct = |cur: f64, prev: f64| -> f64 {
        if prev > 0.0 {
            ((cur - prev) / prev * 100.0 * 10.0).round() / 10.0
        } else {
            0.0
        }
    };
    // Time series: orders/revenue are tracked per-bucket; views/clicks/favorites
    // have no historical event log yet, so those fields default to 0 client-side.
    let series: Vec<Value> = if days == 1 {
        sqlx::query_scalar::<_, Value>(
            "SELECT row_to_json(s) FROM (\
             SELECT to_char(d.hour, 'HH24:00') AS date, \
                    COALESCE(o.cnt,0) AS orders, COALESCE(o.rev,0) AS revenue \
             FROM generate_series(date_trunc('hour', NOW() - interval '23 hours'), \
                                  date_trunc('hour', NOW()), interval '1 hour') AS d(hour) \
             LEFT JOIN (SELECT date_trunc('hour', created_at) AS hour, COUNT(*) AS cnt, \
                               COALESCE(SUM(total_price),0) AS rev \
                        FROM orders WHERE merchant_id = $1 AND created_at >= NOW() - interval '1 day' \
                        GROUP BY 1) o ON o.hour = d.hour \
             ORDER BY d.hour ASC) s",
        )
        .bind(&auth.id)
        .fetch_all(&state.db)
        .await?
    } else {
        sqlx::query_scalar::<_, Value>(
            "SELECT row_to_json(s) FROM (\
             SELECT to_char(d.day, 'YYYY-MM-DD') AS date, \
                    COALESCE(o.cnt,0) AS orders, COALESCE(o.rev,0) AS revenue \
             FROM generate_series(date_trunc('day', NOW() - (($2 - 1)::int * INTERVAL '1 day')), \
                                  date_trunc('day', NOW()), interval '1 day') AS d(day) \
             LEFT JOIN (SELECT date_trunc('day', created_at) AS day, COUNT(*) AS cnt, \
                               COALESCE(SUM(total_price),0) AS rev \
                        FROM orders WHERE merchant_id = $1 \
                        AND created_at >= NOW() - ($2::int * INTERVAL '1 day') \
                        GROUP BY 1) o ON o.day = d.day \
             ORDER BY d.day ASC) s",
        )
        .bind(&auth.id)
        .bind(days)
        .fetch_all(&state.db)
        .await?
    };
    let top_products: Vec<Value> = sqlx::query_scalar::<_, Value>(
        "SELECT row_to_json(t) FROM (\
         SELECT p.id AS product_id, p.title, COALESCE(p.logo_uri,'') AS logo_uri, \
                COUNT(o.id) AS orders_count \
         FROM products p LEFT JOIN orders o ON o.product_id = p.id \
         WHERE p.merchant_id = $1 AND NOT p.is_deleted \
         GROUP BY p.id, p.title, p.logo_uri, p.created_at \
         ORDER BY orders_count DESC, p.created_at DESC LIMIT 5) t",
    )
    .bind(&auth.id)
    .fetch_all(&state.db)
    .await?;
    let generated_at: i64 =
        sqlx::query_scalar("SELECT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint")
            .fetch_one(&state.db)
            .await?;
    Ok(HttpResponse::Ok().json(json!({
        "period": period,
        "generated_at": generated_at,
        "totals": {
            "views": views,
            "clicks": 0,
            "favorites": favorites,
            "orders": orders,
            "revenue": revenue,
            "currency": "MAD",
            "products": products,
            "active_products": active_products,
            "new_products": new_products,
        },
        "rates": {
            "ctr": 0.0,
            "conversion": if views > 0 { orders as f64 / views as f64 } else { 0.0 },
        },
        "growth": {
            "views": 0.0,
            "clicks": 0.0,
            "favorites": 0.0,
            "orders": growth_pct(orders as f64, prev_orders as f64),
            "revenue": growth_pct(revenue, prev_revenue),
        },
        "series": series,
        "top_products": top_products,
    })))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/ai/products/analyze", web::post().to(analyze_product))
        .route("/api/v1/ai/product/{id}/score", web::get().to(product_score))
        .route("/api/v1/ai/feed/ranked", web::post().to(feed_ranked))
        .route("/api/v1/ai/feed/signal", web::post().to(feed_signal))
        .route("/api/v1/ai/search", web::post().to(search))
        .route("/api/v1/ai/search/autocomplete", web::get().to(autocomplete))
        .route("/api/v1/ai/search/trending", web::get().to(trending))
        .route("/api/v1/ai/recommendations", web::post().to(recommendations))
        .route("/api/v1/ai/analytics/report", web::get().to(seller_report))
        .route("/api/v1/ai/analytics/track", web::post().to(track_event))
        .route("/api/v1/ai/products/price-range", web::post().to(price_range))
        .route("/api/v1/moderation/check", web::post().to(moderation_check))
        .route("/api/v1/ai/salescoach/chat", web::post().to(salescoach_chat))
        .route("/api/v1/ai/moderate-content", web::post().to(moderation_check))
        .route("/api/v1/ai/analyze-images", web::post().to(analyze_images))
        .route("/api/v1/analytics/overview", web::get().to(analytics_overview));
}
