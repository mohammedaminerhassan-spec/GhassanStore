use actix_web::{http::StatusCode, HttpResponse, ResponseError};
use serde::Serialize;
use thiserror::Error;

/// Error body is the historical drogon shape: {"error":"<token>"}.
#[derive(Debug, Error)]
pub enum ApiError {
    #[error("{0}")]
    BadRequest(String),
    #[error("unauthorized")]
    Unauthorized,
    #[error("{0}")]
    Forbidden(String),
    #[error("{0}")]
    NotFound(String),
    #[error("{0}")]
    Conflict(String),
    #[error("{0}")]
    PayloadTooLarge(String),
    #[error("{0}")]
    UnsupportedMediaType(String),
    #[error("{0}")]
    RateLimited(String),
    #[error("{0}")]
    NotImplemented(String),
    #[error("{0}")]
    BadGateway(String),
    #[error("{0}")]
    Unavailable(String),
    #[error(transparent)]
    Database(#[from] sqlx::Error),
    #[error(transparent)]
    Internal(#[from] anyhow::Error),
}

#[derive(Serialize)]
struct ErrorBody {
    error: String,
}

impl ApiError {
    pub fn retry_after(&self) -> Option<u64> {
        match self {
            ApiError::RateLimited(_) => Some(60),
            ApiError::Unavailable(_) => Some(5),
            _ => None,
        }
    }
}

impl ResponseError for ApiError {
    fn status_code(&self) -> StatusCode {
        match self {
            ApiError::BadRequest(_) => StatusCode::BAD_REQUEST,
            ApiError::Unauthorized => StatusCode::UNAUTHORIZED,
            ApiError::Forbidden(_) => StatusCode::FORBIDDEN,
            ApiError::NotFound(_) => StatusCode::NOT_FOUND,
            ApiError::Conflict(_) => StatusCode::CONFLICT,
            ApiError::PayloadTooLarge(_) => StatusCode::PAYLOAD_TOO_LARGE,
            ApiError::UnsupportedMediaType(_) => StatusCode::UNSUPPORTED_MEDIA_TYPE,
            ApiError::RateLimited(_) => StatusCode::TOO_MANY_REQUESTS,
            ApiError::NotImplemented(_) => StatusCode::NOT_IMPLEMENTED,
            ApiError::BadGateway(_) => StatusCode::BAD_GATEWAY,
            ApiError::Unavailable(_) => StatusCode::SERVICE_UNAVAILABLE,
            ApiError::Database(err) => match err {
                sqlx::Error::RowNotFound | sqlx::Error::ColumnNotFound(_) => {
                    StatusCode::NOT_FOUND
                }
                sqlx::Error::PoolTimedOut
                | sqlx::Error::PoolClosed
                | sqlx::Error::Io(_)
                | sqlx::Error::Tls(_) => StatusCode::SERVICE_UNAVAILABLE,
                _ => StatusCode::INTERNAL_SERVER_ERROR,
            },
            ApiError::Internal(_) => StatusCode::INTERNAL_SERVER_ERROR,
        }
    }

    fn error_response(&self) -> HttpResponse {
        let token: String = match self {
            ApiError::BadRequest(msg)
            | ApiError::Forbidden(msg)
            | ApiError::NotFound(msg)
            | ApiError::Conflict(msg)
            | ApiError::PayloadTooLarge(msg)
            | ApiError::UnsupportedMediaType(msg)
            | ApiError::RateLimited(msg)
            | ApiError::NotImplemented(msg)
            | ApiError::BadGateway(msg)
            | ApiError::Unavailable(msg) => msg.clone(),
            ApiError::Unauthorized => "unauthorized".to_string(),
            ApiError::Database(err) => match err {
                sqlx::Error::RowNotFound | sqlx::Error::ColumnNotFound(_) => {
                    "not_found".to_string()
                }
                sqlx::Error::PoolTimedOut
                | sqlx::Error::PoolClosed
                | sqlx::Error::Io(_)
                | sqlx::Error::Tls(_) => {
                    log::error!("database unavailable: {err}");
                    "database_unavailable".to_string()
                }
                _ => {
                    log::error!("database error: {err}");
                    "internal".to_string()
                }
            },
            ApiError::Internal(err) => {
                log::error!("internal error: {err}");
                "internal".to_string()
            }
        };
        let mut response = HttpResponse::build(self.status_code()).json(ErrorBody { error: token });
        if let Some(secs) = self.retry_after() {
            response = response
                .insert_header((actix_web::http::header::RETRY_AFTER, secs.to_string()));
        }
        response
    }
}

pub type ApiResult<T> = Result<T, ApiError>;

pub fn bad_request(token: &str) -> ApiError {
    ApiError::BadRequest(token.to_string())
}

pub fn not_found(token: &str) -> ApiError {
    ApiError::NotFound(token.to_string())
}

pub fn forbidden(token: &str) -> ApiError {
    ApiError::Forbidden(token.to_string())
}
