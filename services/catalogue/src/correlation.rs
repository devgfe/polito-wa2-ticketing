use axum::{
    Router,
    extract::Request,
    http::HeaderValue,
    middleware::{self, Next},
    response::Response,
};
use tower_http::trace::{DefaultOnResponse, TraceLayer};
use tracing::{Level, Span};
use uuid::Uuid;

const HEADER: &str = "x-correlation-id";

tokio::task_local! {
    static CURRENT: Uuid;
}

/// L'id della richiesta in corso, se c'è.
pub fn current() -> Option<Uuid> {
    CURRENT.try_with(|id| *id).ok()
}

/// Aggiunge il correlation id (ADR-0009) alle risposte e ai log delle rotte del router.
pub fn with_correlation<S>(router: Router<S>) -> Router<S>
where
    S: Clone + Send + Sync + 'static,
{
    router
        .layer(
            TraceLayer::new_for_http()
                .make_span_with(request_span)
                .on_response(DefaultOnResponse::new().level(Level::INFO)),
        )
        .layer(middleware::from_fn(assign_id))
}

async fn assign_id(request: Request, next: Next) -> Response {
    let id = request
        .headers()
        .get(HEADER)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse().ok())
        .unwrap_or_else(Uuid::new_v4);

    let mut response = CURRENT.scope(id, next.run(request)).await;
    let value = HeaderValue::from_str(&id.to_string()).expect("a uuid is a valid header");
    response.headers_mut().insert(HEADER, value);
    response
}

fn request_span(request: &Request) -> Span {
    tracing::info_span!(
        "request",
        method = %request.method(),
        path = request.uri().path(),
        correlation_id = current().map(tracing::field::display),
    )
}

#[cfg(test)]
mod tests {
    use axum::{
        body::{Body, to_bytes},
        http::StatusCode,
        routing::get,
    };
    use serde_json::Value;
    use tower::ServiceExt; // per .oneshot()

    use super::*;
    use crate::error::AppError;

    const ID: &str = "3c9f2a71-8d4e-4b0f-a6c2-5e1d7f9b3a84";

    async fn call(uri: &str, id: Option<&str>) -> (StatusCode, String, Value) {
        let router = Router::new().route("/ok", get(|| async { "null" })).route(
            "/missing",
            get(|| async { AppError::NotFound("missing".to_string()) }),
        );
        let mut req = Request::builder().uri(uri);
        if let Some(id) = id {
            req = req.header(HEADER, id);
        }

        let res = with_correlation(router)
            .oneshot(req.body(Body::empty()).unwrap())
            .await
            .unwrap();
        let status = res.status();
        let header = res.headers()[HEADER].to_str().unwrap().to_string();
        let bytes = to_bytes(res.into_body(), usize::MAX).await.unwrap();
        (status, header, serde_json::from_slice(&bytes).unwrap())
    }

    #[tokio::test]
    async fn a_valid_id_is_kept_in_lowercase() {
        let (_, header, _) = call("/ok", Some(ID)).await;
        assert_eq!(header, ID);

        let (_, header, _) = call("/ok", Some(&ID.to_uppercase())).await;
        assert_eq!(header, ID);
    }

    #[tokio::test]
    async fn a_missing_or_invalid_id_is_replaced() {
        for id in [None, Some(""), Some("not-a-uuid")] {
            let (_, header, _) = call("/ok", id).await;
            assert!(header.parse::<Uuid>().is_ok(), "{id:?}");
        }
    }

    #[tokio::test]
    async fn every_request_without_an_id_gets_its_own() {
        let (_, first, _) = call("/ok", None).await;
        let (_, second, _) = call("/ok", None).await;
        assert_ne!(first, second);
    }

    #[tokio::test]
    async fn a_problem_carries_the_id_of_its_request() {
        let (status, header, body) = call("/missing", Some(ID)).await;
        assert_eq!(status, StatusCode::NOT_FOUND);
        assert_eq!(header, ID);
        assert_eq!(body["correlationId"], ID);
    }
}
