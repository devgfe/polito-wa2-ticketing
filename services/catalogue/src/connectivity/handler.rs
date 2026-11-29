// POST /api/v1/test/increment  {"value": 41}  ->  {"value": 42}

use axum::{Json, Router, extract::rejection::JsonRejection, routing::post};
use serde::{Deserialize, Serialize};

use super::service;
use crate::error::{AppError, FieldCode, FieldError};

// Generic over the state: the handler uses none, so tests need no AppState.
pub fn router<S: Clone + Send + Sync + 'static>() -> Router<S> {
    Router::new().route("/api/v1/test/increment", post(increment))
}

/// The number to increment.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct IncrementRequest {
    value: i64,
}

/// The number plus one.
#[derive(Serialize)]
struct IncrementResponse {
    value: i64,
}

async fn increment(
    body: Result<Json<IncrementRequest>, JsonRejection>,
) -> Result<Json<IncrementResponse>, AppError> {
    let Json(input) = body?;
    // Milestone 3: proves in the logs that the call reached Catalogue.
    tracing::info!(value = input.value, "connectivity test request received");
    // Overflow is a client error: 422 on the field `value`.
    let value = service::increment(input.value).ok_or_else(|| {
        AppError::Validation(vec![FieldError::new("value", FieldCode::OutOfRange)])
    })?;
    Ok(Json(IncrementResponse { value }))
}

// Milestone 3: HTTP contract tests, in process (no socket, no database).
#[cfg(test)]
mod tests {
    use axum::{
        body::{Body, to_bytes},
        http::{Request, StatusCode},
    };
    use serde_json::{Value, json};
    use tower::ServiceExt;

    use super::router;

    async fn post(body: &str) -> (StatusCode, Value) {
        let request = Request::post("/api/v1/test/increment")
            .header("content-type", "application/json")
            .body(Body::from(body.to_string()))
            .unwrap();
        let response = router::<()>().oneshot(request).await.unwrap();
        let status = response.status();
        let bytes = to_bytes(response.into_body(), usize::MAX).await.unwrap();
        (status, serde_json::from_slice(&bytes).unwrap())
    }

    #[tokio::test]
    async fn a_number_is_answered_incremented_by_one() {
        let (status, body) = post(r#"{"value": 41}"#).await;

        assert_eq!(status, StatusCode::OK);
        assert_eq!(body, json!({"value": 42}));
    }

    #[tokio::test]
    async fn an_overflow_is_a_422_on_the_field_value() {
        let (status, body) = post(r#"{"value": 9223372036854775807}"#).await;

        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
        assert_eq!(body["errors"][0]["field"], "value");
    }

    #[tokio::test]
    async fn a_missing_value_is_a_400() {
        let (status, _) = post("{}").await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
    }
}
