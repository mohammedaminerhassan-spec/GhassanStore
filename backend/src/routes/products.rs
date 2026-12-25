use actix_web::{web, HttpRequest, HttpResponse};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::auth::{require_professional, AuthUser};
use crate::error::{bad_request, not_found, ApiError, ApiResult};
use crate::models::{decode_cursor_ms_id, encode_cursor_ms_id};
use crate::routes::optional_user_id;
use crate::state::AppState;

const PRODUCT_COLUMNS: &str = "p.id, p.title, p.description, p.category, p.quantity, \
    p.price, p.currency, p.logo_uri, p.images_uris, p.images_uris_json, p.reels_uri, \
    p.merchant_id, p.merchant_name, p.merchant_phone, p.facebook_link, p.instagram_link, \
    p.whatsapp_number, p.likes, p.rating, p.date_added, p.latitude, p.longitude, \
    p.address, p.commercial_zone, p.barcode_value, p.barcode_image_uri, p.barcode_type, \
    p.is_visible, p.moderation_status, p.created_at, p.updated_at";

#[derive(Deserialize)]
pub struct ListParams {
    pub limit: Option<i64>,
    pub cursor: Option<String>,
    pub merchant_id: Option<String>,
    #[serde(alias = "merchantId")]
    pub merchant_id_camel: Option<String>,
    pub category: Option<String>,
    pub search: Option<String>,
}

fn merchant_filter(params: &ListParams) -> Option<&str> {
    params
        .merchant_id
        .as_deref()
        .or(params.merchant_id_camel.as_deref())
        .filter(|v| !v.is_empty())
}

pub async fn list(
    state: web::Data<AppState>,
    req: HttpRequest,
    params: web::Query<ListParams>,
) -> ApiResult<HttpResponse> {
    let limit = params.limit.unwrap_or(20).clamp(1, 40);
    let viewer = optional_user_id(&req, &state);
    let merchant_id = merchant_filter(&params).map(str::to_string);
    let is_own_view = merchant_id.is_some()
        && viewer.is_some()
        && merchant_id.as_deref() == viewer.as_deref();
    let category = params.category.clone();
    let search = params
        .search
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(crate::models::escape_like_pattern);
    let cursor = params
        .cursor
        .as_deref()
        .and_then(decode_cursor_ms_id);

    let visibility = if is_own_view {
        "TRUE"
    } else {
        "(p.is_visible AND p.moderation_status = 'approved')"
    };

    let rows: Vec<Value> = sqlx::query_scalar(&format!(
        "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p \
         WHERE NOT p.is_deleted AND {visibility} \
         AND ($1::text IS NULL OR p.merchant_id = $1) \
         AND ($2::text IS NULL OR p.category = $2) \
         AND ($3::text IS NULL OR p.search_vector @@ plainto_tsquery('simple', $3) \
              OR p.title ILIKE '%' || $3 || '%' ESCAPE '\') \
         AND ($4::bigint IS NULL OR (p.date_added, p.id) < ($4, $5)) \
         ORDER BY p.date_added DESC, p.id DESC LIMIT $6) p"
    ))
    .bind(&merchant_id)
    .bind(&category)
    .bind(&search)
    .bind(cursor.as_ref().map(|c| c.0))
    .bind(cursor.as_ref().map(|c| c.1.clone()))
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
            let ms = item.get("date_added").and_then(Value::as_i64)?;
            let id = item.get("id")?.as_str()?;
            Some(encode_cursor_ms_id(ms, id))
        })
    } else {
        None
    };

    let mut response = HttpResponse::Ok();
    if is_own_view {
        response.insert_header(("Cache-Control", "private, no-store"));
    } else {
        response.insert_header(("Cache-Control", "public, max-age=15, stale-while-revalidate=60"));
    }
    response.insert_header(("X-Has-More", has_more.to_string()));
    if let Some(cursor) = &next_cursor {
        response.insert_header(("X-Next-Cursor", cursor.clone()));
        response.insert_header(("X-Prefetch-Next", cursor.clone()));
    }
    Ok(response.json(items))
}

#[derive(Deserialize)]
pub struct ProductBody {
    pub id: Option<String>,
    pub title: Option<String>,
    pub description: Option<String>,
    pub category: Option<String>,
    pub quantity: Option<i64>,
    pub price: Option<f64>,
    pub currency: Option<String>,
    pub logo_uri: Option<String>,
    #[serde(alias = "logoUri")]
    pub logo_uri_camel: Option<String>,
    pub images_uris: Option<String>,
    #[serde(alias = "imagesUris")]
    pub images_uris_camel: Option<String>,
    pub images_uris_json: Option<Value>,
    #[serde(alias = "imagesUrisJson")]
    pub images_uris_json_camel: Option<Value>,
    pub reels_uri: Option<String>,
    #[serde(alias = "reelsUri")]
    pub reels_uri_camel: Option<String>,
    pub latitude: Option<f64>,
    pub longitude: Option<f64>,
    pub address: Option<String>,
    pub commercial_zone: Option<String>,
    #[serde(alias = "commercialZone")]
    pub commercial_zone_camel: Option<String>,
    pub facebook_link: Option<String>,
    #[serde(alias = "facebookLink")]
    pub facebook_link_camel: Option<String>,
    pub instagram_link: Option<String>,
    #[serde(alias = "instagramLink")]
    pub instagram_link_camel: Option<String>,
    pub whatsapp_number: Option<String>,
    #[serde(alias = "whatsappNumber")]
    pub whatsapp_number_camel: Option<String>,
    pub barcode_value: Option<String>,
    #[serde(alias = "barcodeValue")]
    pub barcode_value_camel: Option<String>,
    pub barcode_image_uri: Option<String>,
    #[serde(alias = "barcodeImageUri")]
    pub barcode_image_uri_camel: Option<String>,
    pub barcode_type: Option<String>,
    #[serde(alias = "barcodeType")]
    pub barcode_type_camel: Option<String>,
}

fn pick<'a>(a: Option<&'a String>, b: Option<&'a String>) -> Option<&'a String> {
    a.or(b)
}

async fn load_product(state: &AppState, id: &str) -> ApiResult<Value> {
    sqlx::query_scalar::<_, Value>(&format!(
        "SELECT row_to_json(p) FROM (SELECT {PRODUCT_COLUMNS} FROM products p WHERE p.id = $1 AND NOT p.is_deleted) p"
    ))
    .bind(id)
    .fetch_optional(&state.db)
    .await?
    .ok_or_else(|| not_found("product_not_found"))
}

pub async fn detail(
    state: web::Data<AppState>,
    req: HttpRequest,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    let product = load_product(&state, &path).await?;
    let viewer = optional_user_id(&req, &state);
    let owner = product.get("merchant_id").and_then(Value::as_str);
    let is_owner = viewer.is_some() && owner == viewer.as_deref();
    let deleted = product.get("is_deleted").and_then(Value::as_bool).unwrap_or(false);
    let approved = product.get("moderation_status").and_then(Value::as_str) == Some("approved");
    let visible = product.get("is_visible").and_then(Value::as_bool).unwrap_or(true);
    if deleted || (!approved || !visible) && !is_owner {
        return Err(not_found("product_not_found"));
    }
    Ok(HttpResponse::Ok().json(product))
}

pub async fn create(
    state: web::Data<AppState>,
    auth: AuthUser,
    body: web::Json<ProductBody>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let title = body.title.as_deref().unwrap_or_default().trim();
    let category = body.category.as_deref().unwrap_or_default().trim();
    let price = body.price.unwrap_or(0.0);
    if title.is_empty() || category.is_empty() || !price.is_finite() || price < 0.0 {
        return Err(bad_request("invalid_product"));
    }
    if let Some(qty) = body.quantity {
        if qty < 0 {
            return Err(bad_request("invalid_quantity"));
        }
    }
    let merchant_name: String =
        sqlx::query_scalar("SELECT name FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_one(&state.db)
            .await?;
    let merchant_phone: String =
        sqlx::query_scalar("SELECT phone FROM merchants WHERE id = $1")
            .bind(&auth.id)
            .fetch_one(&state.db)
            .await?;
    let id = match body.id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(client_id) => {
            if client_id.len() > 128
                || !client_id
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
            {
                return Err(bad_request("invalid_id"));
            }
            let exists: bool =
                sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM products WHERE id = $1)")
                    .bind(client_id)
                    .fetch_one(&state.db)
                    .await?;
            if exists {
                return Err(ApiError::Conflict("product_id_conflict".to_string()));
            }
            client_id.to_string()
        }
        None => Uuid::new_v4().to_string(),
    };
    let images_uris = pick(body.images_uris.as_ref(), body.images_uris_camel.as_ref())
        .cloned()
        .unwrap_or_default();
    let images_json = body
        .images_uris_json
        .clone()
        .or_else(|| body.images_uris_json_camel.clone())
        .unwrap_or_else(|| {
            let parts: Vec<&str> = images_uris
                .split(',')
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect();
            json!(parts)
        });
    let lat = body.latitude.unwrap_or(0.0);
    let lng = body.longitude.unwrap_or(0.0);
    if !lat.is_finite() || !(-90.0..=90.0).contains(&lat) || !lng.is_finite() || !(-180.0..=180.0).contains(&lng) {
        return Err(bad_request("invalid_coordinates"));
    }
    sqlx::query(
        "INSERT INTO products (id, title, description, category, quantity, price, currency, \
         logo_uri, images_uris, images_uris_json, reels_uri, merchant_id, merchant_name, \
         merchant_phone, facebook_link, instagram_link, whatsapp_number, latitude, longitude, \
         address, commercial_zone, barcode_value, barcode_image_uri, barcode_type, moderation_status, is_visible) \
         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20,$21,$22,$23,$24,'approved',TRUE)",
    )
    .bind(&id)
    .bind(title)
    .bind(body.description.as_deref().unwrap_or_default())
    .bind(category)
    .bind(body.quantity.unwrap_or(0))
    .bind(price)
    .bind(body.currency.as_deref().unwrap_or("MAD"))
    .bind(pick(body.logo_uri.as_ref(), body.logo_uri_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(&images_uris)
    .bind(&images_json)
    .bind(pick(body.reels_uri.as_ref(), body.reels_uri_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(&auth.id)
    .bind(&merchant_name)
    .bind(&merchant_phone)
    .bind(pick(body.facebook_link.as_ref(), body.facebook_link_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.instagram_link.as_ref(), body.instagram_link_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.whatsapp_number.as_ref(), body.whatsapp_number_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(lat)
    .bind(lng)
    .bind(body.address.as_deref().unwrap_or_default())
    .bind(pick(body.commercial_zone.as_ref(), body.commercial_zone_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.barcode_value.as_ref(), body.barcode_value_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.barcode_image_uri.as_ref(), body.barcode_image_uri_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .bind(pick(body.barcode_type.as_ref(), body.barcode_type_camel.as_ref()).map(|s| s.as_str()).unwrap_or_default())
    .execute(&state.db)
    .await?;
    let product = load_product(&state, &id).await?;
    Ok(HttpResponse::Ok().json(product))
}

pub async fn update(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
    body: web::Json<ProductBody>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let id = path.into_inner();
    let existing = load_product(&state, &id).await?;
    if existing.get("merchant_id").and_then(Value::as_str) != Some(auth.id.as_str()) {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    let mut builder = sqlx::QueryBuilder::new("UPDATE products SET ");
    let mut first = true;
    macro_rules! set_str {
        ($builder:expr, $first:expr, $col:literal, $val:expr) => {
            if let Some(v) = $val {
                if !$first {
                    $builder.push(", ");
                }
                $first = false;
                $builder.push(concat!($col, " = "));
                $builder.push_bind(v.clone());
            }
        };
    }
    set_str!(builder, first, "title", body.title.as_ref());
    set_str!(builder, first, "description", body.description.as_ref());
    set_str!(builder, first, "category", body.category.as_ref());
    set_str!(builder, first, "logo_uri", pick(body.logo_uri.as_ref(), body.logo_uri_camel.as_ref()));
    set_str!(builder, first, "images_uris", pick(body.images_uris.as_ref(), body.images_uris_camel.as_ref()));
    set_str!(builder, first, "reels_uri", pick(body.reels_uri.as_ref(), body.reels_uri_camel.as_ref()));
    set_str!(builder, first, "currency", body.currency.as_ref());
    set_str!(builder, first, "address", body.address.as_ref());
    set_str!(builder, first, "commercial_zone", pick(body.commercial_zone.as_ref(), body.commercial_zone_camel.as_ref()));
    set_str!(builder, first, "facebook_link", pick(body.facebook_link.as_ref(), body.facebook_link_camel.as_ref()));
    set_str!(builder, first, "instagram_link", pick(body.instagram_link.as_ref(), body.instagram_link_camel.as_ref()));
    set_str!(builder, first, "whatsapp_number", pick(body.whatsapp_number.as_ref(), body.whatsapp_number_camel.as_ref()));
    set_str!(builder, first, "barcode_value", pick(body.barcode_value.as_ref(), body.barcode_value_camel.as_ref()));
    set_str!(builder, first, "barcode_image_uri", pick(body.barcode_image_uri.as_ref(), body.barcode_image_uri_camel.as_ref()));
    set_str!(builder, first, "barcode_type", pick(body.barcode_type.as_ref(), body.barcode_type_camel.as_ref()));
    if let Some(quantity) = body.quantity {
        if quantity < 0 {
            return Err(bad_request("invalid_quantity"));
        }
        if !first { builder.push(", "); }
        first = false;
        builder.push("quantity = ");
        builder.push_bind(quantity);
    }
    if let Some(price) = body.price {
        if !price.is_finite() || price < 0.0 {
            return Err(bad_request("invalid_price"));
        }
        if !first { builder.push(", "); }
        first = false;
        builder.push("price = ");
        builder.push_bind(price);
    }
    if let Some(lat) = body.latitude {
        if !lat.is_finite() || !(-90.0..=90.0).contains(&lat) {
            return Err(bad_request("invalid_coordinates"));
        }
        if !first { builder.push(", "); }
        first = false;
        builder.push("latitude = ");
        builder.push_bind(lat);
    }
    if let Some(lng) = body.longitude {
        if !lng.is_finite() || !(-180.0..=180.0).contains(&lng) {
            return Err(bad_request("invalid_coordinates"));
        }
        if !first { builder.push(", "); }
        first = false;
        builder.push("longitude = ");
        builder.push_bind(lng);
    }
    let explicit_images = body.images_uris_json.clone().or_else(|| body.images_uris_json_camel.clone());
    let derived_images = explicit_images.clone().or_else(|| {
        pick(body.images_uris.as_ref(), body.images_uris_camel.as_ref()).map(|raw| {
            let parts: Vec<&str> = raw.split(',').map(str::trim).filter(|s| !s.is_empty()).collect();
            json!(parts)
        })
    });
    if let Some(images) = derived_images {
        if !first { builder.push(", "); }
        first = false;
        builder.push("images_uris_json = ");
        builder.push_bind(images);
    }
    if !first {
        builder.push(" WHERE id = ");
        builder.push_bind(&id);
        builder.build().execute(&state.db).await?;
    }
    let product = load_product(&state, &id).await?;
    Ok(HttpResponse::Ok().json(product))
}

pub async fn delete(
    state: web::Data<AppState>,
    auth: AuthUser,
    path: web::Path<String>,
) -> ApiResult<HttpResponse> {
    require_professional(&state, &auth.id).await?;
    let id = path.into_inner();
    let existing = load_product(&state, &id).await?;
    if existing.get("merchant_id").and_then(Value::as_str) != Some(auth.id.as_str()) {
        return Err(ApiError::Forbidden("forbidden".to_string()));
    }
    sqlx::query("UPDATE products SET is_deleted = TRUE WHERE id = $1")
        .bind(&id)
        .execute(&state.db)
        .await?;
    Ok(HttpResponse::Ok().json(json!({})))
}

pub fn router(cfg: &mut web::ServiceConfig) {
    cfg.route("/api/v1/products", web::get().to(list))
        .route("/api/v1/products", web::post().to(create))
        .route("/api/v1/products/{id}", web::get().to(detail))
        .route("/api/v1/products/{id}", web::put().to(update))
        .route("/api/v1/products/{id}", web::delete().to(delete));
}
