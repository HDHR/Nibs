use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::NaiveDate;
use serde::Deserialize;
use serde_json::json;
use subtle::ConstantTimeEq;

use crate::bot::BotHandler;
use crate::db::{InsertOutcome, NewTransaction, Store};
use crate::telegram::TelegramClient;

const MAX_BODY_BYTES: usize = 16 * 1024;
const MAX_KEY_LEN: usize = 128;
const MAX_MERCHANT_LEN: usize = 200;

pub struct AppState<C: TelegramClient> {
    pub store: Store,
    pub bot: BotHandler<C>,
    pub ingest_token: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct IngestRequest {
    idempotency_key: String,
    merchant: String,
    amount_idr: i64,
    posted_at_millis: i64,
    local_date: String,
}

pub fn build_router<C: TelegramClient + 'static>(state: Arc<AppState<C>>) -> Router {
    Router::new()
        .route("/healthz", get(healthz))
        .route("/api/v1/transactions", post(ingest_transaction::<C>))
        .route("/api/v1/test", post(send_test::<C>))
        .layer(DefaultBodyLimit::max(MAX_BODY_BYTES))
        .with_state(state)
}

async fn healthz() -> impl IntoResponse {
    (StatusCode::OK, "ok")
}

fn is_authorized(headers: &HeaderMap, expected_token: &str) -> bool {
    let Some(raw) = headers.get(header::AUTHORIZATION) else {
        return false;
    };
    let Ok(val) = raw.to_str() else {
        return false;
    };
    let Some(provided) = val.strip_prefix("Bearer ") else {
        return false;
    };
    let a = provided.as_bytes();
    let b = expected_token.as_bytes();
    if a.len() != b.len() {
        return false;
    }
    a.ct_eq(b).into()
}

fn validate_request(req: IngestRequest) -> Result<NewTransaction, &'static str> {
    let key = req.idempotency_key;
    if key.is_empty()
        || key.len() > MAX_KEY_LEN
        || !key
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return Err("invalid idempotencyKey");
    }

    let merchant = req.merchant.trim().to_string();
    if merchant.is_empty() || merchant.chars().count() > MAX_MERCHANT_LEN {
        return Err("invalid merchant");
    }

    if req.amount_idr <= 0 {
        return Err("amountIdr must be positive");
    }

    if req.posted_at_millis <= 0 {
        return Err("postedAtMillis must be positive");
    }

    if req.local_date.len() != 10 || NaiveDate::parse_from_str(&req.local_date, "%Y-%m-%d").is_err() {
        return Err("localDate must be yyyy-MM-dd");
    }

    Ok(NewTransaction {
        idempotency_key: key,
        merchant,
        amount_idr: req.amount_idr,
        posted_at_millis: req.posted_at_millis,
        local_date: req.local_date,
    })
}

async fn ingest_transaction<C: TelegramClient + 'static>(
    State(state): State<Arc<AppState<C>>>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if !is_authorized(&headers, &state.ingest_token) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "unauthorized" })),
        )
            .into_response();
    }

    if body.len() > MAX_BODY_BYTES {
        return (
            StatusCode::PAYLOAD_TOO_LARGE,
            Json(json!({ "error": "payload too large" })),
        )
            .into_response();
    }

    let parsed: IngestRequest = match serde_json::from_slice(&body) {
        Ok(val) => val,
        Err(_) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "invalid json" })),
            )
                .into_response();
        }
    };

    let tx = match validate_request(parsed) {
        Ok(tx) => tx,
        Err(msg) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response();
        }
    };

    let outcome = match state.store.insert_transaction(&tx) {
        Ok(out) => out,
        Err(_) => {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": "database error" })),
            )
                .into_response();
        }
    };

    match outcome {
        InsertOutcome::Duplicate(row) => (
            StatusCode::OK,
            Json(json!({ "status": "duplicate", "id": row.id })),
        )
            .into_response(),
        InsertOutcome::Inserted(row) => match state.bot.try_notify_transaction(&row).await {
            Ok(Some(_)) => (
                StatusCode::OK,
                Json(json!({ "status": "accepted", "id": row.id })),
            )
                .into_response(),
            Ok(None) => (
                StatusCode::OK,
                Json(json!({ "status": "accepted_pending_notify", "id": row.id })),
            )
                .into_response(),
            Err(err) => {
                eprintln!("nibs-server: alert send failed for row {}: {err}", row.id);
                (
                    StatusCode::OK,
                    Json(json!({ "status": "accepted_pending_notify", "id": row.id })),
                )
                    .into_response()
            }
        },
    }
}

async fn send_test<C: TelegramClient + 'static>(
    State(state): State<Arc<AppState<C>>>,
    headers: HeaderMap,
) -> Response {
    if !is_authorized(&headers, &state.ingest_token) {
        return (
            StatusCode::UNAUTHORIZED,
            Json(json!({ "error": "unauthorized" })),
        )
            .into_response();
    }

    match state.bot.send_test_message().await {
        Ok(_) => (StatusCode::OK, Json(json!({ "status": "sent" }))).into_response(),
        Err(err) => {
            eprintln!("nibs-server: test alert failed: {err}");
            (
                StatusCode::BAD_GATEWAY,
                Json(json!({ "error": "telegram send failed" })),
            )
                .into_response()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::telegram::{InlineKeyboard, TelegramError, Update};
    use axum::body::Body;
    use axum::http::Request;
    use http_body_util::BodyExt;
    use std::sync::Mutex;
    use tower::ServiceExt;

    #[derive(Default, Clone)]
    struct MockTelegram {
        sent: Arc<Mutex<Vec<String>>>,
        fail_send: bool,
    }

    #[async_trait::async_trait]
    impl TelegramClient for MockTelegram {
        async fn get_updates(
            &self,
            _offset: Option<i64>,
            _timeout_secs: u64,
        ) -> Result<Vec<Update>, TelegramError> {
            Ok(vec![])
        }

        async fn send_message(
            &self,
            _chat_id: i64,
            html: &str,
            _keyboard: Option<InlineKeyboard>,
        ) -> Result<i64, TelegramError> {
            if self.fail_send {
                return Err(TelegramError("simulated telegram outage".into()));
            }
            let mut s = self.sent.lock().unwrap();
            s.push(html.to_string());
            Ok(s.len() as i64)
        }

        async fn edit_message_reply_markup(
            &self,
            _chat_id: i64,
            _message_id: i64,
            _keyboard: InlineKeyboard,
        ) -> Result<(), TelegramError> {
            Ok(())
        }

        async fn edit_message_text(
            &self,
            _chat_id: i64,
            _message_id: i64,
            _html: &str,
            _keyboard: Option<InlineKeyboard>,
        ) -> Result<(), TelegramError> {
            Ok(())
        }

        async fn answer_callback_query(
            &self,
            _callback_id: &str,
            _text: &str,
        ) -> Result<(), TelegramError> {
            Ok(())
        }
    }

    fn make_app(fail_send: bool) -> (Router, Store, MockTelegram) {
        let store = Store::open_in_memory().unwrap();
        let tg = MockTelegram {
            sent: Arc::new(Mutex::new(vec![])),
            fail_send,
        };
        let bot = BotHandler::new(store.clone(), tg.clone(), 12345, chrono_tz::Asia::Jakarta);
        let state = Arc::new(AppState {
            store: store.clone(),
            bot,
            ingest_token: "super-secret-ingest-token-123".into(),
        });
        (build_router(state), store, tg)
    }

    #[tokio::test]
    async fn healthz_returns_ok_without_auth() {
        let (app, _, _) = make_app(false);
        let resp = app
            .oneshot(Request::get("/healthz").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&bytes[..], b"ok");
    }

    #[tokio::test]
    async fn rejects_missing_and_wrong_bearer_token() {
        let (app, _, _) = make_app(false);
        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::UNAUTHORIZED);

        let resp2 = app
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::AUTHORIZATION, "Bearer wrong-token")
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp2.status(), StatusCode::UNAUTHORIZED);
    }

    #[tokio::test]
    async fn validates_fields_and_rejects_oversized_body() {
        let (app, _, _) = make_app(false);
        let token = "Bearer super-secret-ingest-token-123";

        let bad_payloads = vec![
            serde_json::json!({
                "idempotencyKey": "bad key with space",
                "merchant": "Shop",
                "amountIdr": 1000,
                "postedAtMillis": 1000,
                "localDate": "2026-12-24"
            })
            .to_string(),
            serde_json::json!({
                "idempotencyKey": "k1",
                "merchant": "a".repeat(201),
                "amountIdr": 1000,
                "postedAtMillis": 1000,
                "localDate": "2026-12-24"
            })
            .to_string(),
            serde_json::json!({
                "idempotencyKey": "k1",
                "merchant": "Shop",
                "amountIdr": 0,
                "postedAtMillis": 1000,
                "localDate": "2026-12-24"
            })
            .to_string(),
            serde_json::json!({
                "idempotencyKey": "k1",
                "merchant": "Shop",
                "amountIdr": 1000,
                "postedAtMillis": 1000,
                "localDate": "24-12-2026"
            })
            .to_string(),
        ];

        for body in bad_payloads {
            let resp = app
                .clone()
                .oneshot(
                    Request::post("/api/v1/transactions")
                        .header(header::AUTHORIZATION, token)
                        .header(header::CONTENT_TYPE, "application/json")
                        .body(Body::from(body))
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(resp.status(), StatusCode::BAD_REQUEST);
        }

        let big = "x".repeat(20 * 1024);
        let resp = app
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::AUTHORIZATION, token)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(big))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::PAYLOAD_TOO_LARGE);
    }

    #[tokio::test]
    async fn accepts_transaction_deduplicates_and_survives_telegram_outage() {
        let (app, store, tg) = make_app(false);
        let token = "Bearer super-secret-ingest-token-123";
        let payload = serde_json::json!({
            "idempotencyKey": "tx-uuid-1",
            "merchant": "ShopeePay",
            "amountIdr": 496522,
            "postedAtMillis": 1766565000000i64,
            "localDate": "2026-12-24"
        })
        .to_string();

        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::AUTHORIZATION, token)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(payload.clone()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let json_body: serde_json::Value =
            serde_json::from_slice(&resp.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(json_body["status"], "accepted");
        assert_eq!(tg.sent.lock().unwrap().len(), 1);
        assert!(store.list_unnotified(10).unwrap().is_empty());

        let dup = app
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::AUTHORIZATION, token)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(payload))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(dup.status(), StatusCode::OK);
        let dup_json: serde_json::Value =
            serde_json::from_slice(&dup.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(dup_json["status"], "duplicate");
        assert_eq!(tg.sent.lock().unwrap().len(), 1);

        let (down_app, down_store, _) = make_app(true);
        let resp_down = down_app
            .oneshot(
                Request::post("/api/v1/transactions")
                    .header(header::AUTHORIZATION, token)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "idempotencyKey": "tx-uuid-2",
                            "merchant": "DANA",
                            "amountIdr": 499599,
                            "postedAtMillis": 1766565000000i64,
                            "localDate": "2026-12-24"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp_down.status(), StatusCode::OK);
        let down_json: serde_json::Value =
            serde_json::from_slice(&resp_down.into_body().collect().await.unwrap().to_bytes())
                .unwrap();
        assert_eq!(down_json["status"], "accepted_pending_notify");
        assert_eq!(down_store.list_unnotified(10).unwrap().len(), 1);
    }

    #[tokio::test]
    async fn test_endpoint_returns_200_or_502() {
        let token = "Bearer super-secret-ingest-token-123";
        let (ok_app, _, ok_tg) = make_app(false);
        let r_ok = ok_app
            .oneshot(
                Request::post("/api/v1/test")
                    .header(header::AUTHORIZATION, token)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(r_ok.status(), StatusCode::OK);
        assert_eq!(ok_tg.sent.lock().unwrap().len(), 1);

        let (fail_app, _, _) = make_app(true);
        let r_fail = fail_app
            .oneshot(
                Request::post("/api/v1/test")
                    .header(header::AUTHORIZATION, token)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(r_fail.status(), StatusCode::BAD_GATEWAY);
    }
}
