// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Payment path end to end against the fake Toss API with DEV_MODE off: the owner saves the Toss card in the
//! console (owner code), a checkout is captured, a signed PAYMENT_STATUS_CHANGED arrives, the customer cancels late
//! (a partial refund sent to Toss), and the signed PARTIAL_CANCELED event arrives without moving money again.
//! Needs DATABASE_URL (sqlx::test).

mod common;

use api::auth::Role;
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Request, StatusCode},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use common::{
    call, customer, prod_app_gateways, seed_catalog, staff_token,
    toss::{self, SECURITY_KEY, Shared},
};
use hmac::{Hmac, KeyInit, Mac};
use serde_json::{Value, json};
use sha2::Sha256;
use sqlx::PgPool;
use std::net::SocketAddr;
use tower::ServiceExt;
use uuid::Uuid;

/// POSTs a Toss payment event for `order`, signed with the 보안 키 the way Toss signs (`{body}:{time}`, HMAC-SHA256).
async fn signed_webhook(app: &Router, order: &str, status: &str) -> StatusCode {
    let body = json!({ "eventType": "PAYMENT_STATUS_CHANGED", "createdAt": "x", "data": { "orderId": order, "status": status } }).to_string();
    let time = "1800000000";
    let mut mac = Hmac::<Sha256>::new_from_slice(SECURITY_KEY.as_bytes()).expect("key");
    mac.update(body.as_bytes());
    mac.update(b":");
    mac.update(time.as_bytes());
    let signature = format!("v1:{}", STANDARD.encode(mac.finalize().into_bytes()));
    let mut req = Request::builder()
        .method("POST")
        .uri("/v1/webhooks/tosspayments")
        .header("content-type", "application/json")
        .header("tosspayments-webhook-signature", signature)
        .header("tosspayments-webhook-transmission-time", time)
        .body(Body::from(body))
        .expect("request");
    req.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    app.clone().oneshot(req).await.expect("router").status()
}

async fn late_cancel_policy(db: &PgPool) {
    let policy = json!({ "tiers": [{ "min_days": 3, "percent": 0 }, { "min_days": -100, "percent": 50 }], "min_fee": 0, "reschedule_min_days": 2 });
    sqlx::query("INSERT INTO settings (key, value) VALUES ('cancel_policy', $1) ON CONFLICT (key) DO UPDATE SET value = $1")
        .bind(sqlx::types::Json(policy))
        .execute(db)
        .await
        .expect("policy");
}

/// Production mode against the fake, with the Toss card saved and switched on by the owner (owner code), and one
/// signed-in customer. Returns (prod app, customer, fake).
async fn keyed_prod(pool: &PgPool, phone: &str) -> (Router, common::Customer, Shared) {
    seed_catalog(pool).await;
    let (base, fake) = toss::start().await;
    let dev = common::app(pool.clone());
    let c = customer(&dev, pool, phone).await;
    let prod = prod_app_gateways(pool.clone(), &base).await.app;
    let (owner, owner_id) = staff_token(pool, Role::StaffAdmin).await;
    let seed = b"12345678901234567890";
    common::enrol_owner(pool, owner_id, seed).await;
    let code = format!(
        "{:06}",
        api::totp::code_at(seed, (chrono::Utc::now().timestamp() / api::totp::STEP_SECS) as u64)
    );
    let card = Value::Object(toss::card(true));
    let (st, saved) = common::call_owner(&prod, "PUT", "/v1/admin/setup/tosspayments", &owner, Some(&code), card).await;
    assert_eq!(st, StatusCode::OK, "{saved}");
    (prod, c, fake)
}

/// A booking checkout `days` out; returns (id, amount).
async fn new_checkout(prod: &Router, pool: &PgPool, c: &common::Customer, days: i64) -> (Uuid, i64) {
    let visit = api::util::today_kst() + chrono::Duration::days(days);
    let body = json!({ "kind": "booking", "method": "card",
        "booking": { "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9, "visit_notes": {} } });
    let (st, intent) = call(prod, "POST", "/v1/checkouts", Some(c.token.as_str()), Some(body)).await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    assert_eq!(intent["gateway"], "tosspayments", "{intent}");
    let id: Uuid = intent["id"].as_str().expect("checkout id").parse().expect("uuid");
    let amount = sqlx::query_scalar("SELECT amount FROM checkouts WHERE id = $1")
        .bind(id)
        .fetch_one(pool)
        .await
        .expect("amount");
    (id, amount)
}

async fn confirm(prod: &Router, c: &common::Customer, checkout: Uuid, payment_id: &str) -> (StatusCode, Value) {
    call(
        prod,
        "POST",
        &format!("/v1/checkouts/{checkout}/confirm"),
        Some(c.token.as_str()),
        Some(json!({ "payment_id": payment_id })),
    )
    .await
}

async fn count(pool: &PgPool, sql: &str) -> i64 {
    sqlx::query_scalar(sql).fetch_one(pool).await.expect(sql)
}

async fn status_of(pool: &PgPool, checkout: Uuid) -> String {
    sqlx::query_scalar("SELECT status FROM checkouts WHERE id = $1")
        .bind(checkout)
        .fetch_one(pool)
        .await
        .expect("status")
}

fn error_code(body: &Value) -> Option<&str> {
    body["error"]["code"].as_str()
}

/// MONEY-1: a Toss order is always its checkout's id. Confirming checkout A with B's paid order is refused before
/// anything is read or refunded, and nothing is booked for A.
#[sqlx::test(migrations = "../../migrations")]
async fn a_payment_of_another_checkout_backs_neither_and_is_never_refunded(pool: PgPool) {
    let (prod, c, fake) = keyed_prod(&pool, "010-7100-0101").await;
    let (a, amount_a) = new_checkout(&prod, &pool, &c, 10).await;
    let (b, _) = new_checkout(&prod, &pool, &c, 12).await;
    fake.lock().expect("fake").paid(&b.to_string(), amount_a);

    let (st, body) = confirm(&prod, &c, a, &b.to_string()).await;
    assert_eq!((st, error_code(&body)), (StatusCode::BAD_REQUEST, Some("payment_not_for_checkout")), "{body}");
    let (st, body) = confirm(&prod, &c, a, "pay_random_id").await;
    assert_eq!((st, error_code(&body)), (StatusCode::BAD_REQUEST, Some("payment_not_for_checkout")), "{body}");
    assert_eq!(status_of(&pool, a).await, "pending", "A is not booked with B's payment");
    assert!(fake.lock().expect("fake").calls_of("order").is_empty(), "refused before any lookup");
    assert!(fake.lock().expect("fake").calls_of("cancel").is_empty(), "no provider cancel");
    assert_eq!(count(&pool, "SELECT count(*) FROM refund_queue").await, 0, "no refund queued");
    assert_eq!(count(&pool, "SELECT count(*) FROM bookings").await, 0, "nothing booked");
}

/// MONEY-1 refund guard: a payment already recorded for a booking (here A, re-keyed to B's order the way an old
/// bind rule allowed) is never refunded by B's settle. Staff get one case; A's money stays.
#[sqlx::test(migrations = "../../migrations")]
async fn a_payment_that_already_backs_a_booking_is_not_refunded_by_another_checkout(pool: PgPool) {
    let (prod, c, fake) = keyed_prod(&pool, "010-7100-0102").await;
    let (a, amount_a) = new_checkout(&prod, &pool, &c, 10).await;
    let (b, _) = new_checkout(&prod, &pool, &c, 12).await;
    fake.lock().expect("fake").paid(&a.to_string(), amount_a);
    let (st, done) = confirm(&prod, &c, a, &a.to_string()).await;
    assert_eq!((st, done["status"].as_str()), (StatusCode::OK, Some("paid")), "{done}");
    {
        let mut f = fake.lock().expect("fake");
        f.orders.remove(&a.to_string());
        f.paid(&b.to_string(), amount_a);
    }
    for sql in [
        "UPDATE payments SET provider_tx_id = $1 WHERE provider_tx_id = $2",
        "UPDATE checkouts SET provider_payment_id = $1 WHERE provider_payment_id = $2",
    ] {
        sqlx::query(sql).bind(b.to_string()).bind(a.to_string()).execute(&pool).await.expect(sql);
    }
    // B for another amount takes the mismatch branch; the same amount fails on the payment's unique index.
    for bump in [1000, -1000] {
        sqlx::query("UPDATE checkouts SET amount = amount + $2 WHERE id = $1")
            .bind(b)
            .bind(bump)
            .execute(&pool)
            .await
            .expect("amount");
        assert_eq!(signed_webhook(&prod, &b.to_string(), "DONE").await, StatusCode::OK);
        let (st, body) = confirm(&prod, &c, b, &b.to_string()).await;
        assert_eq!(
            (st, error_code(&body)),
            (StatusCode::BAD_REQUEST, Some("payment_not_for_checkout")),
            "{bump}: {body}"
        );
    }

    assert!(fake.lock().expect("fake").calls_of("cancel").is_empty(), "no provider cancel");
    assert_eq!(count(&pool, "SELECT count(*) FROM refund_queue").await, 0, "no refund queued");
    assert_eq!(status_of(&pool, a).await, "paid");
    assert_eq!(status_of(&pool, b).await, "pending", "B stays as it was");
    assert_eq!(
        count(&pool, "SELECT count(*) FROM payments WHERE status = 'paid' AND refunded_amount = 0").await,
        1,
        "A's payment is untouched"
    );
    assert_eq!(
        count(&pool, "SELECT count(*) FROM cases WHERE kind = 'payment_dispute' AND source = 'provider'").await,
        1,
        "one staff case however often B settles"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn keys_checkout_signed_webhook_partial_refund_and_repeat_webhook(pool: PgPool) {
    // 1. The owner saves the Toss card; the live providers pick it up.
    let (prod, c, fake) = keyed_prod(&pool, "010-7100-0100").await;
    late_cancel_policy(&pool).await;

    // 2. Checkout for a visit two days out, captured through the Toss success page with the stored amount.
    let (checkout, amount) = new_checkout(&prod, &pool, &c, 2).await;
    let capture = json!({ "payment_key": "pk_e2e", "amount": amount });
    let (st, out) = call(&prod, "POST", &format!("/v1/checkouts/{checkout}/toss-confirm"), None, Some(capture)).await;
    assert_eq!((st, out["status"].as_str()), (StatusCode::OK, Some("paid")), "{out}");
    let booking: Uuid = sqlx::query_scalar("SELECT result_booking_id FROM checkouts WHERE id = $1")
        .bind(checkout)
        .fetch_one(&pool)
        .await
        .expect("booking");
    let confirms = fake.lock().expect("fake").calls_of("confirm");
    assert_eq!(confirms.len(), 1);
    assert_eq!(confirms[0].body["amount"].as_i64(), Some(amount), "captured with the amount we stored");

    // 3. Signed DONE for the settled checkout: acknowledged, nothing changes.
    assert_eq!(signed_webhook(&prod, &checkout.to_string(), "DONE").await, StatusCode::OK);
    assert_eq!(count(&pool, "SELECT count(*) FROM payments").await, 1);

    // 4. Late cancel: Toss receives a partial refund of the amount after the fee.
    let tok = Some(c.token.as_str());
    let (_, preview) = call(&prod, "GET", &format!("/v1/bookings/{booking}/cancel-preview"), tok, None).await;
    let fee = preview["fee"].as_i64().expect("fee");
    assert!(fee > 0, "a two-day-out cancel keeps a fee: {preview}");
    let (st, cancelled) = call(
        &prod,
        "POST",
        &format!("/v1/bookings/{booking}/cancel"),
        tok,
        Some(json!({ "accepted_fee": fee })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{cancelled}");
    let refund = amount - fee;
    let sent = fake.lock().expect("fake").calls_of("cancel");
    assert_eq!(sent.len(), 1, "one provider cancel: {sent:?}");
    assert_eq!(sent[0].body["cancelAmount"].as_i64(), Some(refund), "the refund is the amount after the fee");
    assert_eq!(
        sent[0].body["refundableAmount"].as_i64(),
        Some(amount),
        "guarded by the balance our books expect"
    );
    let refunded: i64 = sqlx::query_scalar("SELECT refunded_amount FROM payments WHERE booking_id = $1")
        .bind(booking)
        .fetch_one(&pool)
        .await
        .expect("refunded");
    assert_eq!(refunded, refund, "our ledger records the same partial refund");

    // 5. Toss reports that partial cancel back, signed. The refund is not booked twice.
    assert_eq!(signed_webhook(&prod, &checkout.to_string(), "PARTIAL_CANCELED").await, StatusCode::OK);
    let again: i64 = sqlx::query_scalar("SELECT refunded_amount FROM payments WHERE booking_id = $1")
        .bind(booking)
        .fetch_one(&pool)
        .await
        .expect("refunded");
    assert_eq!(again, refund, "the PARTIAL_CANCELED webhook moves no money");
    assert_eq!(fake.lock().expect("fake").calls_of("cancel").len(), 1, "no second provider cancel");
    assert_eq!(count(&pool, "SELECT count(*) FROM disputes").await, 0, "our own refund is not a dispute");

    // A forged signature is refused.
    let mut req = Request::builder()
        .method("POST")
        .uri("/v1/webhooks/tosspayments")
        .header("content-type", "application/json")
        .header("tosspayments-webhook-signature", "v1:forged")
        .header("tosspayments-webhook-transmission-time", "1800000000")
        .body(Body::from(
            json!({ "eventType": "PAYMENT_STATUS_CHANGED", "data": { "orderId": checkout.to_string(), "status": "CANCELED" } }).to_string(),
        ))
        .expect("request");
    req.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    assert_eq!(prod.clone().oneshot(req).await.expect("router").status(), StatusCode::UNAUTHORIZED);
}
