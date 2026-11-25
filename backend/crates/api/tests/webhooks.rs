// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Provider webhooks over HTTP. Toss Payments: the payment is always re-read, so a replayed event changes nothing
//! and a cancellation made in the Toss console is recorded and flagged once per amount. Toss payouts: the body is
//! ignored and each delivery kicks one payout pass. The PortOne hook is gone. Needs DATABASE_URL (sqlx::test).

mod common;

use api::payout_sync;
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Request, StatusCode, header},
};
use common::{
    TossEnv, call, customer, prod_app_toss, seed_catalog,
    toss::{self, Shared},
};
use serde_json::json;
use sqlx::PgPool;
use std::{net::SocketAddr, sync::atomic::Ordering};
use tower::ServiceExt;
use uuid::Uuid;

/// POSTs `body` unsigned and returns the status.
async fn post(app: &Router, uri: &str, body: Vec<u8>) -> StatusCode {
    let mut req = Request::builder()
        .method("POST")
        .uri(uri)
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body))
        .expect("request");
    req.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    app.clone().oneshot(req).await.expect("router").status()
}

fn status_event(order: &str, status: &str) -> Vec<u8> {
    json!({ "eventType": "PAYMENT_STATUS_CHANGED", "createdAt": "x", "data": { "orderId": order, "status": status } })
        .to_string()
        .into_bytes()
}

#[sqlx::test(migrations = "../../migrations")]
async fn the_portone_hook_is_gone(pool: PgPool) {
    let app = common::app(pool);
    let body = json!({ "type": "Transaction.Paid", "data": { "paymentId": "pay_1" } }).to_string().into_bytes();
    assert_eq!(post(&app, "/v1/webhooks/portone", body).await, StatusCode::NOT_FOUND);
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_replayed_toss_event_settles_a_checkout_once(pool: PgPool) {
    seed_catalog(&pool).await;
    let app = common::app(pool.clone());
    let c = customer(&app, &pool, "010-7100-0009").await;
    let visit = api::util::today_kst() + chrono::Duration::days(10);
    let intent_body = json!({ "kind": "booking", "method": "card",
        "booking": { "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9, "visit_notes": {} } });
    let (st, intent) = call(&app, "POST", "/v1/checkouts", Some(c.token.as_str()), Some(intent_body)).await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    let checkout = intent["id"].as_str().expect("id").to_string();
    let body = status_event(&checkout, "DONE");
    assert_eq!(post(&app, "/v1/webhooks/tosspayments", body.clone()).await, StatusCode::OK);
    let (status, booking): (String, Option<String>) = sqlx::query_as("SELECT status, result_booking_id::text FROM checkouts WHERE id = $1::uuid")
        .bind(&checkout)
        .fetch_one(&pool)
        .await
        .expect("checkout");
    assert_eq!(status, "paid", "the first delivery settles the checkout");
    assert_eq!(post(&app, "/v1/webhooks/tosspayments", body).await, StatusCode::OK);
    let (after_status, after_booking): (String, Option<String>) = sqlx::query_as("SELECT status, result_booking_id::text FROM checkouts WHERE id = $1::uuid")
        .bind(&checkout)
        .fetch_one(&pool)
        .await
        .expect("checkout");
    assert_eq!((after_status, after_booking), (status, booking), "the replay changes nothing");
    let (payments,): (i64,) = sqlx::query_as("SELECT count(*) FROM payments WHERE provider_tx_id = $1")
        .bind(&checkout)
        .fetch_one(&pool)
        .await
        .expect("count");
    assert_eq!(payments, 1, "one Toss payment is recorded once");
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_webhook_ignores_the_body_and_kicks_one_pass(pool: PgPool) {
    let app = common::app(pool);
    let before = payout_sync::KICK_CALLS.load(Ordering::SeqCst);
    let status = post(&app, "/v1/webhooks/toss", b"not even json".to_vec()).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(payout_sync::KICK_CALLS.load(Ordering::SeqCst) - before, 1);
}

const TOTAL: i64 = 110_000;
const ORDER: &str = "order-console-cancel-test";

/// Production mode with the Toss card on, and the fake holding a paid `ORDER` with `cancelled` taken back.
async fn prod(pool: &PgPool, cancelled: i64) -> (TossEnv, Shared) {
    let (base, fake) = toss::start().await;
    set_cancelled(&fake, cancelled);
    (prod_app_toss(pool.clone(), &base, true).await, fake)
}

/// What Toss reports for `ORDER`: a payment of `TOTAL` with `cancelled` taken back.
fn set_cancelled(fake: &Shared, cancelled: i64) {
    let mut f = fake.lock().expect("fake");
    f.paid(ORDER, TOTAL);
    let p = f.orders.get_mut(ORDER).expect("order");
    p["balanceAmount"] = json!(TOTAL - cancelled);
    p["status"] = json!(if cancelled == TOTAL { "CANCELED" } else { "PARTIAL_CANCELED" });
}

/// A paid Toss booking payment whose order is `ORDER`, with `refunded` already given back. Returns (booking, payment).
async fn paid_booking(db: &PgPool, refunded: i64) -> (Uuid, Uuid) {
    seed_catalog(db).await;
    let user: Uuid = sqlx::query_scalar("INSERT INTO users (phone, name) VALUES ('01070000009', 'webhook') RETURNING id")
        .fetch_one(db)
        .await
        .expect("user");
    let booking: Uuid = sqlx::query_scalar(
        "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount, created_at)
         VALUES ('BKW-1', $1, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 1, $2, $2, 0, now()) RETURNING id",
    )
    .bind(user)
    .bind(TOTAL)
    .fetch_one(db)
    .await
    .expect("booking");
    let status = if refunded > 0 { "partially_refunded" } else { "paid" };
    let payment: Uuid = sqlx::query_scalar(
        "INSERT INTO payments (booking_id, amount, kind, status, refunded_amount, provider, provider_tx_id, idempotency_key)
         VALUES ($1, $2, 'full', $3, $4, 'tosspayments', $5, $5) RETURNING id",
    )
    .bind(booking)
    .bind(TOTAL)
    .bind(status)
    .bind(refunded)
    .bind(ORDER)
    .fetch_one(db)
    .await
    .expect("payment");
    (booking, payment)
}

/// The payment's recorded refunded amount and status.
async fn payment_state(db: &PgPool, payment: Uuid) -> (i64, String) {
    sqlx::query_as("SELECT refunded_amount, status FROM payments WHERE id = $1")
        .bind(payment)
        .fetch_one(db)
        .await
        .expect("payment")
}

/// Open disputes and payment-dispute cases on a booking.
async fn flags(db: &PgPool, booking: Uuid) -> (i64, i64) {
    sqlx::query_as(
        "SELECT (SELECT count(*) FROM disputes d JOIN payments p ON p.id = d.payment_id WHERE p.booking_id = $1),
                (SELECT count(*) FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute')",
    )
    .bind(booking)
    .fetch_one(db)
    .await
    .expect("flags")
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_cancel_from_the_toss_console_is_recorded_and_flagged_once(pool: PgPool) {
    let (booking, payment) = paid_booking(&pool, 0).await;
    let (env, _) = prod(&pool, 30_000).await;
    let body = status_event(ORDER, "PARTIAL_CANCELED");
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body.clone()).await, StatusCode::OK);
    assert_eq!(
        payment_state(&pool, payment).await,
        (30_000, "partially_refunded".into()),
        "refunded amount follows Toss"
    );
    assert_eq!(flags(&pool, booking).await, (1, 1), "one dispute and one staff case");
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body).await, StatusCode::OK);
    assert_eq!(
        payment_state(&pool, payment).await,
        (30_000, "partially_refunded".into()),
        "the replay changes nothing"
    );
    assert_eq!(flags(&pool, booking).await, (1, 1), "the replay opens nothing new");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_full_cancel_from_the_toss_console_refunds_the_payment_and_flags_it_once(pool: PgPool) {
    let (booking, payment) = paid_booking(&pool, 0).await;
    let (env, _) = prod(&pool, TOTAL).await;
    let body = status_event(ORDER, "CANCELED");
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body.clone()).await, StatusCode::OK);
    assert_eq!(payment_state(&pool, payment).await, (TOTAL, "refunded".into()), "full refund follows Toss");
    assert_eq!(flags(&pool, booking).await, (1, 1), "one dispute and one staff case");
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body).await, StatusCode::OK);
    assert_eq!(flags(&pool, booking).await, (1, 1), "the replay opens nothing new");
}

#[sqlx::test(migrations = "../../migrations")]
async fn each_console_partial_cancel_opens_its_own_dispute(pool: PgPool) {
    let (booking, payment) = paid_booking(&pool, 0).await;
    let (env, fake) = prod(&pool, 30_000).await;
    let body = status_event(ORDER, "PARTIAL_CANCELED");
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body.clone()).await, StatusCode::OK);
    assert_eq!(flags(&pool, booking).await, (1, 1));
    set_cancelled(&fake, 40_000);
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body).await, StatusCode::OK);
    assert_eq!(payment_state(&pool, payment).await, (40_000, "partially_refunded".into()));
    assert_eq!(flags(&pool, booking).await, (2, 2), "the second console refund opens its own dispute and case");
}

#[sqlx::test(migrations = "../../migrations")]
async fn cancel_we_made_is_recorded_without_a_flag(pool: PgPool) {
    let (booking, payment) = paid_booking(&pool, 30_000).await;
    let (env, _) = prod(&pool, 30_000).await;
    assert_eq!(
        post(&env.app, "/v1/webhooks/tosspayments", status_event(ORDER, "PARTIAL_CANCELED")).await,
        StatusCode::OK
    );
    assert_eq!(payment_state(&pool, payment).await, (30_000, "partially_refunded".into()));
    assert_eq!(flags(&pool, booking).await, (0, 0), "a refund the app already recorded is not a dispute");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_full_cancel_from_the_toss_console_cancels_the_queued_tax_invoice_request(pool: PgPool) {
    let (booking, payment) = paid_booking(&pool, 0).await;
    let checkout: Uuid = sqlx::query_scalar(
        "INSERT INTO checkouts (user_id, kind, booking_id, method, amount, status, expires_at)
         VALUES ((SELECT user_id FROM bookings WHERE id = $1), 'booking', $1, 'card', $2, 'paid', now() + interval '1 day') RETURNING id",
    )
    .bind(booking)
    .bind(TOTAL)
    .fetch_one(&pool)
    .await
    .expect("checkout");
    let request: Uuid = sqlx::query_scalar(
        "INSERT INTO tax_invoice_requests (checkout_id, payment_id, business_number, company_name, email, state)
         VALUES ($1, $2, '2208162517', 'CONSOLE-CO', 'tax@example.test', 'requested') RETURNING id",
    )
    .bind(checkout)
    .bind(payment)
    .fetch_one(&pool)
    .await
    .expect("request");
    let (env, _) = prod(&pool, TOTAL).await;
    assert_eq!(
        post(&env.app, "/v1/webhooks/tosspayments", status_event(ORDER, "CANCELED")).await,
        StatusCode::OK
    );
    let state: String = sqlx::query_scalar("SELECT state FROM tax_invoice_requests WHERE id = $1")
        .bind(request)
        .fetch_one(&pool)
        .await
        .expect("state");
    assert_eq!(state, "cancelled", "a full refund from the console cancels the open request");
}

#[sqlx::test(migrations = "../../migrations")]
async fn an_unknown_event_is_acknowledged_and_ignored(pool: PgPool) {
    let (env, fake) = prod(&pool, 0).await;
    let body = json!({ "eventType": "BILLING_DELETED", "data": { "billingKey": "k" } })
        .to_string()
        .into_bytes();
    assert_eq!(post(&env.app, "/v1/webhooks/tosspayments", body).await, StatusCode::OK);
    assert!(fake.lock().expect("fake").calls.is_empty(), "nothing to look up");
}
