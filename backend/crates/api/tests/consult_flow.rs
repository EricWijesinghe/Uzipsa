// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Consult-first booking (Uzipsa V1): a request charges nothing and holds no seat; staff's payment request sets the
//! price, visit slot and deadline and holds the seat; the customer may put a coupon on it and pays the rest in full,
//! once; unpaid requests expire through the normal cancel path; unpriced requests close after their wished date; paid
//! visits complete the day after. Every money path is checked against the payments table.

mod common;

use api::{auth::Role, routes::consult, state::AppState};
use axum::{Router, http::StatusCode};
use chrono::{Datelike, Duration, NaiveDate, Utc, Weekday};
use common::{Customer, call, consult_app, customer, seed_catalog, staff_token, verified_pro};
use serde_json::{Value, json};
use sqlx::PgPool;
use uuid::Uuid;

/// A weekday `days` out, so no peak surcharge moves the estimate.
fn weekday_in(days: i64) -> NaiveDate {
    let mut d = api::util::today_kst() + Duration::days(days);
    while matches!(d.weekday(), Weekday::Sat | Weekday::Sun) {
        d += Duration::days(1);
    }
    d
}

fn code(b: &Value) -> &str {
    b["error"]["code"].as_str().unwrap_or_default()
}

struct Env {
    app: Router,
    state: AppState,
    pool: PgPool,
    desk: String,
    admin: String,
}

async fn env(pool: PgPool) -> Env {
    seed_catalog(&pool).await;
    let (app, state) = consult_app(pool.clone());
    // A stored switch wins over the startup seed, so the consult-first flow is turned on like a console save.
    sqlx::query("INSERT INTO settings (key, value) VALUES ('reg.consult_first', 'true') ON CONFLICT (key) DO UPDATE SET value = 'true'")
        .execute(&pool)
        .await
        .expect("consult_first on");
    let desk = staff_token(&pool, Role::StaffConsultant).await.0;
    let admin = staff_token(&pool, Role::StaffAdmin).await.0;
    Env { app, state, pool, desk, admin }
}

/// A studio clean asked for `visit` at 9 (a fixed service; the app sends a card it must not be charged on).
async fn request(e: &Env, c: &Customer, visit: NaiveDate) -> (StatusCode, Value) {
    call(
        &e.app,
        "POST",
        "/v1/bookings",
        Some(c.token.as_str()),
        Some(json!({ "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9,
                     "visit_notes": {}, "payment_method_id": c.card })),
    )
    .await
}

async fn request_id(e: &Env, c: &Customer, visit: NaiveDate) -> Uuid {
    let (st, b) = request(e, c, visit).await;
    assert_eq!(st, StatusCode::OK, "request: {b}");
    b["id"].as_str().expect("id").parse().expect("uuid")
}

async fn send(e: &Env, id: Uuid, body: Value) -> (StatusCode, Value) {
    call(
        &e.app,
        "POST",
        &format!("/v1/admin/bookings/{id}/send-quote"),
        Some(e.desk.as_str()),
        Some(body),
    )
    .await
}

/// Sends `price` for `visit` at `hour`; returns the quote message.
async fn send_ok(e: &Env, id: Uuid, price: i64, visit: NaiveDate, hour: u8) -> Value {
    let (st, msg) = send(e, id, json!({ "final_price": price, "visit_date": visit, "start_hour": hour })).await;
    assert_eq!(st, StatusCode::OK, "send-quote: {msg}");
    msg
}

async fn booking(e: &Env, c: &Customer, id: Uuid) -> Value {
    let (st, b) = call(&e.app, "GET", &format!("/v1/bookings/{id}"), Some(c.token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    b
}

async fn choose_coupon(e: &Env, c: &Customer, id: Uuid, coupon: Option<Uuid>) -> (StatusCode, Value) {
    call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{id}/coupon"),
        Some(c.token.as_str()),
        Some(json!({ "coupon_id": coupon })),
    )
    .await
}

/// Pays the request with the saved card, bound to `b` (the booking as the app last loaded it) and quote message `msg`.
async fn pay(e: &Env, c: &Customer, b: &Value, msg: &Value) -> (StatusCode, Value) {
    let body = json!({
        "payment_method_id": c.card, "expected_deposit": b["deposit"], "expected_final_price": b["final_price"],
        "expected_quote_message_id": msg["id"],
    });
    call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{}/deposit", b["id"].as_str().expect("id")),
        Some(c.token.as_str()),
        Some(body),
    )
    .await
}

async fn coupon(pool: &PgPool, user: Uuid, amount: i64) -> Uuid {
    sqlx::query_scalar("INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'manual', $2, now() + interval '30 days') RETURNING id")
        .bind(user)
        .bind(amount)
        .fetch_one(pool)
        .await
        .expect("coupon")
}

async fn coupon_holder(pool: &PgPool, id: Uuid) -> Option<Uuid> {
    sqlx::query_scalar("SELECT used_booking_id FROM coupons WHERE id = $1")
        .bind(id)
        .fetch_one(pool)
        .await
        .expect("coupon")
}

/// (kind, amount, refunded, status) of every payment on the booking, oldest first.
async fn payments(pool: &PgPool, id: Uuid) -> Vec<(String, i64, i64, String)> {
    sqlx::query_as("SELECT kind, amount, refunded_amount, status FROM payments WHERE booking_id = $1 ORDER BY created_at")
        .bind(id)
        .fetch_all(pool)
        .await
        .expect("payments")
}

/// Customer inbox rows of one kind.
async fn notices(pool: &PgPool, user: Uuid, kind: &str) -> i64 {
    sqlx::query_scalar("SELECT count(*) FROM notifications WHERE owner_role = 'customer' AND owner_id = $1 AND kind = $2")
        .bind(user)
        .bind(kind)
        .fetch_one(pool)
        .await
        .expect("notifications")
}

async fn system_codes(pool: &PgPool, id: Uuid) -> Vec<String> {
    sqlx::query_scalar(
        "SELECT m.body->>'code' FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
          WHERE t.booking_id = $1 AND m.kind = 'system' ORDER BY m.created_at, m.id",
    )
    .bind(id)
    .fetch_all(pool)
    .await
    .expect("chat")
}

async fn capacity(pool: &PgPool, hour: i16, seats: i32) {
    sqlx::query("INSERT INTO slot_capacity (start_hour, capacity) VALUES ($1, $2) ON CONFLICT (start_hour) DO UPDATE SET capacity = $2")
        .bind(hour)
        .bind(seats)
        .execute(pool)
        .await
        .expect("capacity");
}

async fn exec(pool: &PgPool, sql: &str, id: Uuid) {
    sqlx::query(sql).bind(id).execute(pool).await.expect(sql);
}

async fn put_business(e: &Env, values: Value) -> (StatusCode, Value) {
    call(
        &e.app,
        "PUT",
        "/v1/admin/settings/business",
        Some(e.admin.as_str()),
        Some(json!({ "values": values })),
    )
    .await
}

#[sqlx::test(migrations = "../../migrations")]
async fn every_service_starts_as_a_free_consultation_that_holds_no_seat(pool: PgPool) {
    let e = env(pool).await;
    let a = customer(&e.app, &e.pool, "010-7100-0001").await;
    let b = customer(&e.app, &e.pool, "010-7100-0002").await;
    let visit = weekday_in(5);
    capacity(&e.pool, 9, 1).await;

    let (st, first) = request(&e, &a, visit).await;
    assert_eq!(st, StatusCode::OK, "{first}");
    assert_eq!(first["status"], 0, "consultation, not paid: {first}");
    assert_eq!(first["final_price"], Value::Null);
    assert_eq!(first["paid_amount"], 0);
    assert_eq!(first["estimate"], 45_000, "the catalogue price is only an estimate: {first}");
    assert_eq!(first["pay_due_at"], Value::Null);
    let first_id: Uuid = first["id"].as_str().expect("id").parse().expect("uuid");
    assert!(payments(&e.pool, first_id).await.is_empty(), "nothing charged at request");
    assert_eq!(system_codes(&e.pool, first_id).await, ["consultation_received"]);
    // The slot has one seat and the first request does not hold it.
    let (st, second) = request(&e, &b, visit).await;
    assert_eq!(st, StatusCode::OK, "an unpriced request holds no seat: {second}");

    // Counts services and a whole-home clean without answers are asked for the same way.
    let (st, sofa) = call(
        &e.app,
        "POST",
        "/v1/bookings",
        Some(a.token.as_str()),
        Some(json!({ "service_code": "sofa", "address_id": a.address, "visit_date": visit, "start_hour": 13, "counts": [1, 0, 0, 1] })),
    )
    .await;
    assert_eq!((st, &sofa["status"]), (StatusCode::OK, &json!(0)), "{sofa}");
    assert!(sofa["estimate"].as_i64().is_some_and(|v| v > 0 && v <= 178_000), "catalogue estimate: {sofa}");
    assert_eq!(sofa["unit_counts"], json!([1, 0, 0, 1]));
    let (st, whole) = call(
        &e.app,
        "POST",
        "/v1/bookings",
        Some(b.token.as_str()),
        Some(json!({ "service_code": "whole_home", "address_id": b.address, "visit_date": visit, "start_hour": 8 })),
    )
    .await;
    assert_eq!((st, &whole["status"], &whole["estimate"]), (StatusCode::OK, &json!(0), &Value::Null), "{whole}");
    // A move is priced from its answers, so those stay required.
    let (st, mv) = call(
        &e.app,
        "POST",
        "/v1/bookings",
        Some(b.token.as_str()),
        Some(json!({ "service_code": "move_out", "address_id": b.address, "visit_date": visit, "start_hour": 8 })),
    )
    .await;
    assert_eq!((st, code(&mv)), (StatusCode::BAD_REQUEST, "answers_required"), "{mv}");
    // Paying up front is closed: the booking checkout refuses.
    let (st, ck) = call(
        &e.app,
        "POST",
        "/v1/checkouts",
        Some(a.token.as_str()),
        Some(json!({ "kind": "booking", "method": "card",
                     "booking": { "service_code": "studio", "address_id": a.address, "visit_date": visit, "start_hour": 9 } })),
    )
    .await;
    assert_eq!((st, code(&ck)), (StatusCode::BAD_REQUEST, "consultation_required"), "{ck}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn open_requests_per_customer_are_capped_by_the_owner_setting(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0003").await;
    let visit = weekday_in(6);
    let mut ids = Vec::new();
    for _ in 0..3 {
        ids.push(request_id(&e, &c, visit).await);
    }
    // A priced request is still open: it counts too.
    send_ok(&e, ids[0], 45_000, visit, 10).await;
    let (st, b) = request(&e, &c, visit).await;
    assert_eq!((st, code(&b)), (StatusCode::CONFLICT, "too_many_open_requests"), "default cap 3: {b}");

    let (st, doc) = put_business(&e, json!({ "max_open_quote_requests": 4 })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    request_id(&e, &c, visit).await;
    // A closed request frees its place.
    let (st, _) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{}/cancel", ids[1]),
        Some(c.token.as_str()),
        Some(json!({})),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    request_id(&e, &c, visit).await;
    let (st, b) = request(&e, &c, visit).await;
    assert_eq!((st, code(&b)), (StatusCode::CONFLICT, "too_many_open_requests"), "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn payment_request_sets_price_slot_and_deadline_and_takes_the_seat(pool: PgPool) {
    let e = env(pool).await;
    let a = customer(&e.app, &e.pool, "010-7100-0004").await;
    let b = customer(&e.app, &e.pool, "010-7100-0005").await;
    let wish = weekday_in(5);
    let visit = weekday_in(8);
    capacity(&e.pool, 7, 1).await;
    let first = request_id(&e, &a, wish).await;
    let second = request_id(&e, &b, wish).await;

    // The hour must be within the owner's visit hours (07-20 by default), with date and hour together.
    for (hour, ok) in [(6u8, false), (21, false), (20, true)] {
        let (st, r) = send(&e, first, json!({ "final_price": 50_000, "visit_date": visit, "start_hour": hour })).await;
        assert_eq!(st == StatusCode::OK, ok, "hour {hour}: {r}");
    }
    let (st, r) = send(&e, first, json!({ "final_price": 50_000, "visit_date": visit })).await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "invalid_slot"), "date without an hour: {r}");
    let (st, r) = send(
        &e,
        first,
        json!({ "final_price": 50_000, "visit_date": api::util::today_kst(), "start_hour": 9 }),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::UNPROCESSABLE_ENTITY, "date_out_of_range"), "not today: {r}");

    let before = Utc::now();
    let msg = send_ok(&e, first, 50_000, visit, 7).await;
    let body = &msg["body"];
    assert_eq!(
        (body["final_price"].as_i64(), body["deposit"].as_i64(), body["balance"].as_i64()),
        (Some(50_000), Some(50_000), Some(0))
    );
    assert_eq!(body["full"], true, "{body}");
    assert_eq!(
        (body["visit_date"].clone(), body["start_hour"].clone()),
        (json!(visit), json!(7)),
        "the card shows the visit staff set"
    );
    let row = booking(&e, &a, first).await;
    assert_eq!((row["visit_date"].clone(), row["start_hour"].clone()), (json!(visit), json!(7)));
    assert_eq!(row["deposit"], 50_000, "the whole price is due at once");
    let due: chrono::DateTime<Utc> = serde_json::from_value(row["pay_due_at"].clone()).expect("pay_due_at");
    assert!(
        due >= before + Duration::hours(48) - Duration::seconds(5) && due <= Utc::now() + Duration::hours(48),
        "{due}"
    );
    assert_eq!(body["pay_due_at"], row["pay_due_at"]);

    // The request now holds the only seat at 07: another request cannot be sent there, but can be elsewhere.
    let (st, r) = send(&e, second, json!({ "final_price": 50_000, "visit_date": visit, "start_hour": 7 })).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "slot_full"), "{r}");
    send_ok(&e, second, 50_000, visit, 8).await;
    // Its own re-send does not count against itself.
    send_ok(&e, first, 55_000, visit, 7).await;

    // The owner narrows the hours and shortens the window.
    let (st, doc) = put_business(&e, json!({ "visit_hour_start": 9, "payment_request_hours": 24 })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    let (st, r) = send(&e, second, json!({ "final_price": 50_000, "visit_date": visit, "start_hour": 8 })).await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "invalid_slot"), "{r}");
    send_ok(&e, second, 50_000, visit, 9).await;
    let row = booking(&e, &b, second).await;
    let due: chrono::DateTime<Utc> = serde_json::from_value(row["pay_due_at"].clone()).expect("pay_due_at");
    assert!(due <= Utc::now() + Duration::hours(24), "24 hour window: {due}");
    let (st, r) = put_business(&e, json!({ "visit_hour_start": 21 })).await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "threshold_order"), "start after end: {r}");

    // The apps read the rules from the public config.
    let (st, cfg) = call(&e.app, "GET", "/v1/config", None, None).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(cfg["booking"]["consult_first"], true, "{cfg}");
    assert!(cfg["booking"]["payment_request_hours"].is_i64(), "{cfg}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn full_payment_with_a_coupon_is_one_full_payment_and_no_balance(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0006").await;
    let visit = weekday_in(9);
    let id = request_id(&e, &c, weekday_in(5)).await;
    let cp = coupon(&e.pool, c.user, 5_000).await;

    let (st, r) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "quote_not_sent"), "no coupon before the price: {r}");
    let msg = send_ok(&e, id, 45_000, visit, 10).await;
    let (st, b) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!(
        (b["deposit"].as_i64(), b["discount"].as_i64(), b["final_price"].as_i64()),
        (Some(40_000), Some(5_000), Some(45_000))
    );
    assert_eq!(coupon_holder(&e.pool, cp).await, Some(id), "held by the request");

    // Paying the card amount without the coupon is a changed price.
    let stale = json!({ "id": id, "deposit": 45_000, "final_price": 45_000 });
    let (st, r) = pay(&e, &c, &stale, &msg).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "price_changed"), "{r}");
    assert_eq!(r["error"]["current"], 40_000, "{r}");

    let (st, paid) = pay(&e, &c, &b, &msg).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
    assert_eq!(
        (paid["status"].as_i64(), paid["paid_amount"].as_i64(), paid["balance_paid"].as_bool()),
        (Some(1), Some(40_000), Some(true))
    );
    assert_eq!(
        payments(&e.pool, id).await,
        [("full".to_string(), 40_000, 0, "paid".to_string())],
        "one full payment, not a deposit"
    );
    assert_eq!(coupon_holder(&e.pool, cp).await, Some(id), "used by the paid booking");
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("deposit_paid"));
    assert_eq!(notices(&e.pool, c.user, "payment.receipt").await, 1, "a saved-card payment tells the customer");
    let full: Option<bool> = sqlx::query_scalar(
        "SELECT (m.body->'params'->>'full')::bool FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
          WHERE t.booking_id = $1 AND m.body->>'code' = 'deposit_paid'",
    )
    .bind(id)
    .fetch_one(&e.pool)
    .await
    .expect("deposit_paid");
    assert_eq!(full, Some(true));

    // Nothing more can be paid or changed.
    let (st, r) = pay(&e, &c, &paid, &msg).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "already_confirmed"), "{r}");
    let (st, r) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{id}/balance"),
        Some(c.token.as_str()),
        Some(json!({ "payment_method_id": c.card })),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "balance_not_due"), "{r}");
    let (st, r) = choose_coupon(&e, &c, id, None).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "already_confirmed"), "{r}");
    let (st, r) = send(&e, id, json!({ "final_price": 60_000, "visit_date": visit, "start_hour": 10 })).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "not_open_quote"), "{r}");
    assert_eq!(payments(&e.pool, id).await.len(), 1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_coupon_covering_the_price_confirms_without_a_charge(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0007").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    let big = coupon(&e.pool, c.user, 100_000).await;
    let (st, b) = choose_coupon(&e, &c, id, Some(big)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!((b["deposit"].as_i64(), b["discount"].as_i64()), (Some(0), Some(45_000)), "capped at the price");

    let (st, r) = call(
        &e.app,
        "POST",
        "/v1/checkouts",
        Some(c.token.as_str()),
        Some(
            json!({ "kind": "deposit", "booking_id": id, "method": "card", "expected_deposit": 0, "expected_final_price": 45_000,
                     "expected_quote_message_id": msg["id"] }),
        ),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "amount_required"), "the PG cannot take 0: {r}");
    let body = json!({ "expected_deposit": 0, "expected_final_price": 45_000, "expected_quote_message_id": msg["id"] });
    let (st, paid) = call(&e.app, "POST", &format!("/v1/bookings/{id}/deposit"), Some(c.token.as_str()), Some(body)).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
    assert_eq!(
        (paid["status"].as_i64(), paid["paid_amount"].as_i64(), paid["balance_paid"].as_bool()),
        (Some(1), Some(0), Some(true))
    );
    assert!(payments(&e.pool, id).await.is_empty(), "nothing charged");
    assert_eq!(
        notices(&e.pool, c.user, "booking.status").await,
        1,
        "the customer hears the booking is confirmed"
    );
    assert_eq!(notices(&e.pool, c.user, "payment.receipt").await, 0, "no money moved: no receipt");

    // An amount above zero still needs a card.
    let c2 = customer(&e.app, &e.pool, "010-7100-0017").await;
    let id2 = request_id(&e, &c2, weekday_in(5)).await;
    let msg2 = send_ok(&e, id2, 45_000, weekday_in(7), 9).await;
    let body = json!({ "expected_deposit": 45_000, "expected_final_price": 45_000, "expected_quote_message_id": msg2["id"] });
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{id2}/deposit"), Some(c2.token.as_str()), Some(body)).await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "payment_method_required"), "{r}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_checkout_pays_the_request_in_full(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0008").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 80_000, weekday_in(7), 13).await;
    let cp = coupon(&e.pool, c.user, 10_000).await;
    let (st, b) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!(st, StatusCode::OK, "{b}");

    let (st, intent) = call(
        &e.app,
        "POST",
        "/v1/checkouts",
        Some(c.token.as_str()),
        Some(
            json!({ "kind": "deposit", "booking_id": id, "method": "card", "expected_deposit": 70_000, "expected_final_price": 80_000,
                     "expected_quote_message_id": msg["id"] }),
        ),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    assert_eq!(
        (intent["amount"].as_i64(), intent["order_name"].as_str()),
        (Some(70_000), Some("청소 예약")),
        "{intent}"
    );
    let uri = format!("/v1/checkouts/{}/confirm", intent["id"].as_str().expect("id"));
    let (st, done) = call(&e.app, "POST", &uri, Some(c.token.as_str()), Some(json!({ "payment_id": "dev:card" }))).await;
    assert_eq!((st, done["status"].as_str()), (StatusCode::OK, Some("paid")), "{done}");
    let row = booking(&e, &c, id).await;
    assert_eq!(
        (row["status"].as_i64(), row["paid_amount"].as_i64(), row["balance_paid"].as_bool()),
        (Some(1), Some(70_000), Some(true))
    );
    let pays = payments(&e.pool, id).await;
    assert_eq!(pays.len(), 1);
    assert_eq!((pays[0].0.as_str(), pays[0].1), ("full", 70_000), "{pays:?}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_new_price_voids_the_old_card_and_gives_the_coupon_back(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0009").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let old = send_ok(&e, id, 50_000, weekday_in(7), 9).await;
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let (st, with_coupon) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!(st, StatusCode::OK, "{with_coupon}");

    let new = send_ok(&e, id, 60_000, weekday_in(8), 14).await;
    let row = booking(&e, &c, id).await;
    assert_eq!(
        (row["deposit"].as_i64(), row["discount"].as_i64(), row["coupon_id"].clone()),
        (Some(60_000), Some(0), Value::Null),
        "{row}"
    );
    assert_eq!(coupon_holder(&e.pool, cp).await, None, "the coupon is back with the customer");
    // The old card cannot be paid, even at its own amount.
    let (st, r) = pay(&e, &c, &with_coupon, &old).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "price_changed"), "{r}");
    let old_row = json!({ "id": id, "deposit": 60_000, "final_price": 60_000 });
    let (st, r) = pay(&e, &c, &old_row, &old).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "price_changed"), "older card id: {r}");
    let (st, paid) = pay(&e, &c, &row, &new).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
    assert_eq!(payments(&e.pool, id).await, [("full".to_string(), 60_000, 0, "paid".to_string())]);
}

#[sqlx::test(migrations = "../../migrations")]
async fn coupon_choice_follows_the_coupon_rules_and_binds_one_request(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0010").await;
    let other = customer(&e.app, &e.pool, "010-7100-0011").await;
    let a = request_id(&e, &c, weekday_in(5)).await;
    let b = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, a, 45_000, weekday_in(7), 9).await;
    send_ok(&e, b, 45_000, weekday_in(7), 10).await;

    let theirs = coupon(&e.pool, other.user, 5_000).await;
    let (st, _) = choose_coupon(&e, &c, a, Some(theirs)).await;
    assert_eq!(st, StatusCode::NOT_FOUND, "another customer's coupon");
    let expired: Uuid =
        sqlx::query_scalar("INSERT INTO coupons (user_id, name, amount, expires_at) VALUES ($1, 'old', 5000, now() - interval '1 day') RETURNING id")
            .bind(c.user)
            .fetch_one(&e.pool)
            .await
            .expect("coupon");
    let (st, r) = choose_coupon(&e, &c, a, Some(expired)).await;
    assert_eq!(code(&r), "coupon_expired", "{st} {r}");
    let kitchen: Uuid = sqlx::query_scalar(
        "INSERT INTO coupons (user_id, name, amount, service_code, expires_at) VALUES ($1, 'k', 5000, 'kitchen', now() + interval '1 day') RETURNING id",
    )
    .bind(c.user)
    .fetch_one(&e.pool)
    .await
    .expect("coupon");
    let (st, r) = choose_coupon(&e, &c, a, Some(kitchen)).await;
    assert_eq!(code(&r), "coupon_wrong_service", "{st} {r}");

    // One coupon, two requests at once: exactly one holds it.
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let (ra, rb) = tokio::join!(choose_coupon(&e, &c, a, Some(cp)), choose_coupon(&e, &c, b, Some(cp)));
    let wins = [&ra, &rb].iter().filter(|r| r.0 == StatusCode::OK).count();
    assert_eq!(wins, 1, "{ra:?} {rb:?}");
    let loser = if ra.0 == StatusCode::OK { &rb } else { &ra };
    assert_eq!((loser.0, code(&loser.1)), (StatusCode::CONFLICT, "coupon_used"), "{loser:?}");
    let holder = coupon_holder(&e.pool, cp).await.expect("held");
    // Re-choosing it on the same request is fine; taking it off frees it and restores the price.
    let (st, _) = choose_coupon(&e, &c, holder, Some(cp)).await;
    assert_eq!(st, StatusCode::OK);
    let (st, off) = choose_coupon(&e, &c, holder, None).await;
    assert_eq!(st, StatusCode::OK, "{off}");
    assert_eq!((off["deposit"].as_i64(), off["discount"].as_i64()), (Some(45_000), Some(0)));
    assert_eq!(coupon_holder(&e.pool, cp).await, None);
    // Someone else's request is not found.
    let (st, _) = choose_coupon(&e, &other, a, None).await;
    assert_eq!(st, StatusCode::NOT_FOUND);
}

#[sqlx::test(migrations = "../../migrations")]
async fn an_unpaid_request_expires_through_the_cancel_path(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0012").await;
    let rival = customer(&e.app, &e.pool, "010-7100-0013").await;
    let visit = weekday_in(7);
    capacity(&e.pool, 11, 1).await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, visit, 11).await;
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let (st, b) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let other = request_id(&e, &rival, weekday_in(5)).await;
    let (st, r) = send(&e, other, json!({ "final_price": 45_000, "visit_date": visit, "start_hour": 11 })).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "slot_full"), "{r}");

    // Not due yet: the pass leaves it.
    assert_eq!(consult::expire_payment_requests(&e.state).await.expect("pass"), 0);
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id).await;
    // Past the deadline it cannot be paid, even before the pass runs, and its seat is free.
    let (st, r) = pay(&e, &c, &b, &msg).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    let (st, r) = choose_coupon(&e, &c, id, None).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    let (st, r) = call(&e.app, "POST", &format!("/v1/admin/bookings/{id}/resend-quote"), Some(e.desk.as_str()), None).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    send_ok(&e, other, 45_000, visit, 11).await;

    assert_eq!(consult::pass(&e.state).await.expect("pass"), 1);
    let row = booking(&e, &c, id).await;
    assert_eq!(row["status"], -1, "{row}");
    assert!(row["cancelled_at"].is_string());
    assert_eq!(coupon_holder(&e.pool, cp).await, None, "the coupon is given back");
    assert!(payments(&e.pool, id).await.is_empty(), "nothing was charged, nothing refunded");
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("pay_request_expired"));
    let hours: Option<i64> = sqlx::query_scalar(
        "SELECT (m.body->'params'->>'hours')::bigint FROM chat_messages m JOIN chat_threads t ON t.id = m.thread_id
          WHERE t.booking_id = $1 AND m.body->>'code' = 'pay_request_expired'",
    )
    .bind(id)
    .fetch_one(&e.pool)
    .await
    .expect("hours");
    assert_eq!(hours, Some(48));
    // The normal cancel path ran: the customer is told and the intent is audited as the system's.
    let told: i64 = sqlx::query_scalar("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.cancelled'")
        .bind(c.user)
        .fetch_one(&e.pool)
        .await
        .expect("notifications");
    assert_eq!(told, 1);
    let audited: i64 = sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'booking.cancel_intent' AND target = $1 AND actor_role = 'system'")
        .bind(id.to_string())
        .fetch_one(&e.pool)
        .await
        .expect("audit");
    assert_eq!(audited, 1);
    assert_eq!(consult::pass(&e.state).await.expect("pass"), 0, "once");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_request_re_sent_after_its_deadline_is_not_expired(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0014").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id).await;
    // Staff send a new price before the pass: a fresh window.
    let msg = send_ok(&e, id, 47_000, weekday_in(7), 9).await;
    assert_eq!(consult::pass(&e.state).await.expect("pass"), 0);
    let row = booking(&e, &c, id).await;
    assert_eq!(row["status"], 0);
    let (st, paid) = pay(&e, &c, &row, &msg).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_toss_payment_landing_after_the_deadline_is_refunded(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0015").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    let (st, intent) = call(
        &e.app,
        "POST",
        "/v1/checkouts",
        Some(c.token.as_str()),
        Some(
            json!({ "kind": "deposit", "booking_id": id, "method": "card", "expected_deposit": 45_000, "expected_final_price": 45_000,
                     "expected_quote_message_id": msg["id"] }),
        ),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", id).await;
    let uri = format!("/v1/checkouts/{}/confirm", intent["id"].as_str().expect("id"));
    let (st, r) = call(&e.app, "POST", &uri, Some(c.token.as_str()), Some(json!({ "payment_id": "dev:card" }))).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    let ck: String = sqlx::query_scalar("SELECT status FROM checkouts WHERE id = $1::uuid")
        .bind(intent["id"].as_str().expect("id"))
        .fetch_one(&e.pool)
        .await
        .expect("checkout");
    assert_eq!(ck, "refunded", "the money went back");
    assert!(payments(&e.pool, id).await.is_empty(), "no payment recorded on the booking");
    assert_eq!(booking(&e, &c, id).await["status"], 0);
    assert_eq!(consult::pass(&e.state).await.expect("pass"), 1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn an_unpriced_request_closes_the_day_after_its_wished_date(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0016").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let priced = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, priced, 45_000, weekday_in(7), 9).await;
    let today = api::util::today_kst();
    sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
        .bind(id)
        .bind(today)
        .execute(&e.pool)
        .await
        .expect("date");
    assert_eq!(
        consult::close_stale_requests(&e.state).await.expect("pass"),
        0,
        "the wished day itself is still open"
    );
    for b in [id, priced] {
        sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
            .bind(b)
            .bind(today - Duration::days(1))
            .execute(&e.pool)
            .await
            .expect("date");
    }
    assert_eq!(consult::close_stale_requests(&e.state).await.expect("pass"), 1, "only the unpriced one");
    assert_eq!(booking(&e, &c, id).await["status"], -1);
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("request_expired"));
    assert_eq!(booking(&e, &c, priced).await["status"], 0, "a priced request waits for its own deadline");
}

/// A studio request priced at 45,000 and paid with a 5,000 coupon. Returns the booking id.
async fn paid_booking(e: &Env, c: &Customer, visit: NaiveDate, coupon_id: Option<Uuid>) -> Uuid {
    let id = request_id(e, c, weekday_in(5)).await;
    let msg = send_ok(e, id, 45_000, visit, 9).await;
    let b = match coupon_id {
        Some(cp) => {
            let (st, b) = choose_coupon(e, c, id, Some(cp)).await;
            assert_eq!(st, StatusCode::OK, "{b}");
            b
        }
        None => booking(e, c, id).await,
    };
    let (st, paid) = pay(e, c, &b, &msg).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
    id
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_paid_visit_completes_the_day_after_unless_cancelled_or_switched_off(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0018").await;
    let id = paid_booking(&e, &c, weekday_in(7), None).await;
    let cancelled = paid_booking(&e, &c, weekday_in(7), None).await;
    let partner = paid_booking(&e, &c, weekday_in(7), None).await;
    let (st, _) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{cancelled}/cancel"),
        Some(c.token.as_str()),
        Some(json!({})),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    let today = api::util::today_kst();
    sqlx::query("UPDATE bookings SET visit_date = $1 WHERE id = ANY($2)")
        .bind(today)
        .bind(vec![id, cancelled, partner])
        .execute(&e.pool)
        .await
        .expect("date");
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 0, "not on the visit day");

    sqlx::query("UPDATE bookings SET visit_date = $1 WHERE id = ANY($2)")
        .bind(today - Duration::days(1))
        .bind(vec![id, cancelled, partner])
        .execute(&e.pool)
        .await
        .expect("date");
    let (st, doc) = put_business(&e, json!({ "auto_complete_visits": false })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 0, "switched off");
    let (st, doc) = put_business(&e, json!({ "auto_complete_visits": true })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    let pro: Uuid = sqlx::query_scalar("INSERT INTO pros (name, phone, team_name) VALUES ('p', '01099990001', 't') RETURNING id")
        .fetch_one(&e.pool)
        .await
        .expect("pro");
    sqlx::query("UPDATE bookings SET pro_id = $2, status = 2 WHERE id = $1")
        .bind(partner)
        .bind(pro)
        .execute(&e.pool)
        .await
        .expect("pro");

    assert_eq!(consult::pass(&e.state).await.expect("pass"), 1);
    let row = booking(&e, &c, id).await;
    assert_eq!((row["status"].as_i64(), row["completed_at"].is_string()), (Some(3), true), "{row}");
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("job_completed"));
    assert_eq!(booking(&e, &c, cancelled).await["status"], -1, "a cancelled visit stays cancelled");
    assert_eq!(booking(&e, &c, partner).await["status"], 2, "a partner's job completes through the partner app");
    let told: i64 = sqlx::query_scalar("SELECT count(*) FROM notifications WHERE owner_id = $1 AND kind = 'booking.completed'")
        .bind(c.user)
        .fetch_one(&e.pool)
        .await
        .expect("notifications");
    assert_eq!(told, 1);
    let (st, r) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{id}/review"),
        Some(c.token.as_str()),
        Some(json!({ "rating": 5, "body": "좋아요" })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "the review opens: {r}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn staff_complete_a_paid_visit_and_cashback_counts_the_coupon_as_settled(pool: PgPool) {
    let e = env(pool).await;
    sqlx::query("INSERT INTO settings (key, value) VALUES ('points_policy', $1)")
        .bind(json!({ "enabled": true, "earn_bps": 1000, "welcome_points": 0, "referral_points": 0, "expiry_days": 365, "notify_days": 30, "max_use_bps": 10000 }))
        .execute(&e.pool)
        .await
        .expect("points");
    let c = customer(&e.app, &e.pool, "010-7100-0019").await;
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let id = paid_booking(&e, &c, weekday_in(7), Some(cp)).await;
    let (st, done) = call(
        &e.app,
        "POST",
        &format!("/v1/admin/bookings/{id}/status"),
        Some(e.desk.as_str()),
        Some(json!({ "status": 3 })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "confirmed -> completed without a partner: {done}");
    assert_eq!(done["status"], 3);
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("job_completed"));
    let earned: i64 = sqlx::query_scalar("SELECT COALESCE(SUM(amount), 0)::bigint FROM points_ledger WHERE booking_id = $1 AND kind = 'earn'")
        .bind(id)
        .fetch_one(&e.pool)
        .await
        .expect("points");
    assert_eq!(earned, 4_000, "10% of the 40,000 paid: the coupon share is not owed");
}

#[sqlx::test(migrations = "../../migrations")]
async fn cancelling_keeps_the_policy_and_returns_the_coupon_on_a_full_refund(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0020").await;
    // Unpaid: free, coupon back, nothing refunded.
    let open = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, open, 45_000, weekday_in(7), 9).await;
    let cp_open = coupon(&e.pool, c.user, 5_000).await;
    let (st, _) = choose_coupon(&e, &c, open, Some(cp_open)).await;
    assert_eq!(st, StatusCode::OK);
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{open}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK, "{r}");
    assert_eq!(coupon_holder(&e.pool, cp_open).await, None);

    // Paid, more than two days out: the full 40,000 back and the coupon too.
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let id = paid_booking(&e, &c, weekday_in(10), Some(cp)).await;
    let (st, preview) = call(&e.app, "GET", &format!("/v1/bookings/{id}/cancel-preview"), Some(c.token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!((preview["refund"].as_i64(), preview["fee"].as_i64()), (Some(40_000), Some(0)), "{preview}");
    assert_eq!(preview["reschedule_allowed"], false, "staff set the slot; the customer asks in the chat");
    let (st, r) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{id}/reschedule"),
        Some(c.token.as_str()),
        Some(json!({ "visit_date": weekday_in(12), "start_hour": 9 })),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "reschedule_closed"), "{r}");
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK, "{r}");
    assert_eq!(payments(&e.pool, id).await, [("full".to_string(), 40_000, 40_000, "refunded".to_string())]);
    assert_eq!(coupon_holder(&e.pool, cp).await, None, "a full refund returns the coupon");

    // Inside two days the customer cannot cancel in the app; staff refund part and the coupon stays used.
    let cp2 = coupon(&e.pool, c.user, 5_000).await;
    let late = paid_booking(&e, &c, weekday_in(7), Some(cp2)).await;
    sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
        .bind(late)
        .bind(api::util::today_kst() + Duration::days(1))
        .execute(&e.pool)
        .await
        .expect("date");
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{late}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::CONFLICT, "closed window: {r}");
    let (st, r) = call(
        &e.app,
        "POST",
        &format!("/v1/admin/bookings/{late}/cancel"),
        Some(e.admin.as_str()),
        Some(json!({ "refund_amount": 20_000 })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{r}");
    assert_eq!(
        payments(&e.pool, late).await,
        [("full".to_string(), 40_000, 20_000, "partially_refunded".to_string())]
    );
    assert_eq!(coupon_holder(&e.pool, cp2).await, Some(late), "a fee keeps the coupon used");
}

#[sqlx::test(migrations = "../../migrations")]
async fn two_payment_requests_racing_for_the_last_seat_get_one_seat(pool: PgPool) {
    let e = env(pool).await;
    let a = customer(&e.app, &e.pool, "010-7100-0021").await;
    let b = customer(&e.app, &e.pool, "010-7100-0022").await;
    let visit = weekday_in(7);
    capacity(&e.pool, 15, 1).await;
    let ra = request_id(&e, &a, weekday_in(5)).await;
    let rb = request_id(&e, &b, weekday_in(5)).await;
    let body = json!({ "final_price": 45_000, "visit_date": visit, "start_hour": 15 });
    let (x, y) = tokio::join!(send(&e, ra, body.clone()), send(&e, rb, body));
    let codes = [x.0, y.0];
    assert!(codes.contains(&StatusCode::OK) && codes.contains(&StatusCode::CONFLICT), "{x:?} {y:?}");
    let held: i64 = sqlx::query_scalar("SELECT count(*) FROM bookings WHERE visit_date = $1 AND start_hour = 15 AND final_price IS NOT NULL")
        .bind(visit)
        .fetch_one(&e.pool)
        .await
        .expect("count");
    assert_eq!(held, 1);
    // Once the winner's request has expired, the seat is free for the other.
    let winner = if x.0 == StatusCode::OK { ra } else { rb };
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 second' WHERE id = $1", winner).await;
    let loser = if winner == ra { rb } else { ra };
    send_ok(&e, loser, 45_000, visit, 15).await;
}

#[sqlx::test(migrations = "../../migrations")]
async fn paying_while_staff_re_send_charges_at_most_the_current_price(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0023").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    let row = booking(&e, &c, id).await;
    let (p, r) = tokio::join!(
        pay(&e, &c, &row, &msg),
        send(&e, id, json!({ "final_price": 50_000, "visit_date": weekday_in(7), "start_hour": 9 }))
    );
    let after = booking(&e, &c, id).await;
    let pays = payments(&e.pool, id).await;
    match (p.0, r.0) {
        (StatusCode::OK, StatusCode::CONFLICT) => {
            assert_eq!(code(&r.1), "not_open_quote");
            assert_eq!((after["status"].as_i64(), after["final_price"].as_i64()), (Some(1), Some(45_000)));
            assert_eq!(pays, [("full".to_string(), 45_000, 0, "paid".to_string())]);
        }
        (StatusCode::CONFLICT, StatusCode::OK) => {
            assert!(matches!(code(&p.1), "price_changed" | "booking_changed"), "{p:?}");
            assert_eq!((after["status"].as_i64(), after["final_price"].as_i64()), (Some(0), Some(50_000)));
            assert!(pays.is_empty(), "{pays:?}");
        }
        other => panic!("both or neither went through: {other:?} {p:?} {r:?}"),
    }
}

#[sqlx::test(migrations = "../../migrations")]
async fn the_slot_list_counts_only_paid_bookings_and_payable_requests(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0024").await;
    let visit = weekday_in(7);
    capacity(&e.pool, 9, 1).await;
    let available = |slots: &Value| slots.as_array().expect("slots").iter().find(|s| s["start_hour"] == 9).expect("09")["available"].clone();
    let slots = |e: &Env| {
        let app = e.app.clone();
        async move { call(&app, "GET", &format!("/v1/slots?date={visit}"), None, None).await.1 }
    };
    // Wished for that slot but unpriced: still open.
    request_id(&e, &c, visit).await;
    assert_eq!(available(&slots(&e).await), true);
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, visit, 9).await;
    assert_eq!(available(&slots(&e).await), false, "a payable request holds it");
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 second' WHERE id = $1", id).await;
    assert_eq!(available(&slots(&e).await), true, "an expired one does not");
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() + interval '1 hour' WHERE id = $1", id).await;
    let (st, _) = pay(&e, &c, &booking(&e, &c, id).await, &msg).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(available(&slots(&e).await), false, "a paid booking holds it");
    let (st, _) = call(&e.app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(available(&slots(&e).await), true, "a cancelled one does not");
}

/// The visit start of `date` at `hour` (KST) as UTC.
fn visit_start(date: NaiveDate, hour: u32) -> chrono::DateTime<Utc> {
    domain::peak::kst_to_utc(date, hour).expect("kst")
}

async fn pay_due(pool: &PgPool, id: Uuid) -> Option<chrono::DateTime<Utc>> {
    sqlx::query_scalar("SELECT pay_due_at FROM bookings WHERE id = $1")
        .bind(id)
        .fetch_one(pool)
        .await
        .expect("pay_due_at")
}

/// Moves the request's visit to today 00:00 KST (already started) while its deadline stays ahead.
async fn start_the_visit(pool: &PgPool, id: Uuid) {
    sqlx::query("UPDATE bookings SET visit_date = $2, start_hour = 0, pay_due_at = now() + interval '1 hour' WHERE id = $1")
        .bind(id)
        .bind(api::util::today_kst())
        .execute(pool)
        .await
        .expect("start");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_request_cannot_be_paid_once_its_visit_has_started(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0030").await;
    // Sent today for tomorrow 07:00: the 48 hour window would end after the visit, so it ends at the visit start.
    let tomorrow = api::util::today_kst() + Duration::days(1);
    let id = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, id, 45_000, tomorrow, 7).await;
    assert_eq!(pay_due(&e.pool, id).await, Some(visit_start(tomorrow, 7)), "capped at the visit start");
    // A re-send keeps the cap.
    let msg = send_ok(&e, id, 46_000, tomorrow, 8).await;
    assert_eq!(pay_due(&e.pool, id).await, Some(visit_start(tomorrow, 8)), "re-send capped too");
    // A visit further out keeps the full window.
    let later = request_id(&e, &c, weekday_in(5)).await;
    let before = Utc::now();
    send_ok(&e, later, 45_000, weekday_in(7), 9).await;
    assert!(pay_due(&e.pool, later).await.expect("due") >= before + Duration::hours(48) - Duration::seconds(5));

    // Once the visit has started the request cannot be paid, whatever its deadline says, and the pass expires it.
    start_the_visit(&e.pool, id).await;
    let (st, r) = pay(&e, &c, &booking(&e, &c, id).await, &msg).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    assert!(payments(&e.pool, id).await.is_empty(), "nothing charged");
    assert_eq!(consult::expire_payment_requests(&e.state).await.expect("pass"), 1);
    let row = booking(&e, &c, id).await;
    assert_eq!(row["status"], -1, "{row}");
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("pay_request_expired"));
    assert_eq!(booking(&e, &c, later).await["status"], 0, "the other request is still open");
    // Expired, never completed: the next-day pass has nothing to do with it.
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 0);
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_toss_payment_landing_after_the_visit_start_is_refunded(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0031").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    let (st, intent) = call(
        &e.app,
        "POST",
        "/v1/checkouts",
        Some(c.token.as_str()),
        Some(
            json!({ "kind": "deposit", "booking_id": id, "method": "card", "expected_deposit": 45_000, "expected_final_price": 45_000,
                     "expected_quote_message_id": msg["id"] }),
        ),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    start_the_visit(&e.pool, id).await;
    let uri = format!("/v1/checkouts/{}/confirm", intent["id"].as_str().expect("id"));
    let (st, r) = call(&e.app, "POST", &uri, Some(c.token.as_str()), Some(json!({ "payment_id": "dev:card" }))).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "payment_request_expired"), "{r}");
    let ck: String = sqlx::query_scalar("SELECT status FROM checkouts WHERE id = $1::uuid")
        .bind(intent["id"].as_str().expect("id"))
        .fetch_one(&e.pool)
        .await
        .expect("checkout");
    assert_eq!(ck, "refunded", "the money went back");
    assert!(payments(&e.pool, id).await.is_empty(), "no payment recorded on the booking");
    assert_eq!(booking(&e, &c, id).await["status"], 0, "not confirmed");
    assert_eq!(consult::pass(&e.state).await.expect("pass"), 1, "expired by the minute job");
    assert_eq!(booking(&e, &c, id).await["status"], -1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_price_without_a_deadline_gets_one_on_the_next_pass(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0032").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let near = request_id(&e, &c, weekday_in(5)).await;
    let tomorrow = api::util::today_kst() + Duration::days(1);
    send_ok(&e, id, 45_000, weekday_in(7), 9).await;
    send_ok(&e, near, 45_000, tomorrow, 7).await;
    // As an older release (during a rollback) writes a price: no deadline.
    sqlx::query("UPDATE bookings SET pay_due_at = NULL WHERE id = ANY($1)")
        .bind(vec![id, near])
        .execute(&e.pool)
        .await
        .expect("null");
    let before = Utc::now();
    assert_eq!(
        consult::expire_payment_requests(&e.state).await.expect("pass"),
        0,
        "given a window, not cancelled"
    );
    let due = pay_due(&e.pool, id).await.expect("deadline set");
    assert!(
        due >= before + Duration::hours(48) - Duration::seconds(5) && due <= Utc::now() + Duration::hours(48),
        "{due}"
    );
    assert_eq!(pay_due(&e.pool, near).await, Some(visit_start(tomorrow, 7)), "capped at the visit start");
}

#[sqlx::test(migrations = "../../migrations")]
async fn only_visits_paid_through_a_payment_request_complete_by_themselves(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0033").await;
    let v1 = paid_booking(&e, &c, weekday_in(7), None).await;
    let backlog = paid_booking(&e, &c, weekday_in(7), None).await;
    // A pre-V1 booking staff never closed: no payment request deadline, visit long past.
    sqlx::query("UPDATE bookings SET pay_due_at = NULL, visit_date = $2 WHERE id = $1")
        .bind(backlog)
        .bind(api::util::today_kst() - Duration::days(90))
        .execute(&e.pool)
        .await
        .expect("backlog");
    sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
        .bind(v1)
        .bind(api::util::today_kst() - Duration::days(1))
        .execute(&e.pool)
        .await
        .expect("v1");
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 1);
    assert_eq!(booking(&e, &c, v1).await["status"], 3);
    assert_eq!(booking(&e, &c, backlog).await["status"], 1, "the backlog stays with staff");
    assert!(!system_codes(&e.pool, backlog).await.iter().any(|c| c == "job_completed"));
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_deposit_only_visit_is_not_completed_by_itself(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0034").await;
    let full = paid_booking(&e, &c, weekday_in(7), None).await;
    let deposit_only = paid_booking(&e, &c, weekday_in(7), None).await;
    // A quote request that paid only its 10% deposit inside its 48h window, visit now past, balance unpaid.
    sqlx::query("UPDATE bookings SET visit_date = $2, final_price = 45000, discount = 0, paid_amount = 4500, balance_paid = FALSE WHERE id = $1")
        .bind(deposit_only)
        .bind(api::util::today_kst() - Duration::days(1))
        .execute(&e.pool)
        .await
        .expect("deposit only");
    sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
        .bind(full)
        .bind(api::util::today_kst() - Duration::days(1))
        .execute(&e.pool)
        .await
        .expect("full");
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 1, "only the paid-in-full visit");
    assert_eq!(booking(&e, &c, full).await["status"], 3);
    assert_eq!(booking(&e, &c, deposit_only).await["status"], 1, "the unpaid balance stays with staff");
    assert!(!system_codes(&e.pool, deposit_only).await.iter().any(|c| c == "job_completed"));
}

#[sqlx::test(migrations = "../../migrations")]
async fn any_hour_in_the_visit_hours_is_valid_and_seats_follow_slot_capacity(pool: PgPool) {
    let e = env(pool).await;
    let a = customer(&e.app, &e.pool, "010-7100-0034").await;
    let b = customer(&e.app, &e.pool, "010-7100-0035").await;
    let visit = weekday_in(8);
    let first = request_id(&e, &a, weekday_in(5)).await;
    let second = request_id(&e, &b, weekday_in(5)).await;
    // 16:00 is in no public slot list and has no slot_capacity row: no seat limit.
    send_ok(&e, first, 45_000, visit, 16).await;
    send_ok(&e, second, 45_000, visit, 16).await;
    // With a row, its seats count.
    capacity(&e.pool, 17, 1).await;
    send_ok(&e, first, 45_000, visit, 17).await;
    let (st, r) = send(&e, second, json!({ "final_price": 45_000, "visit_date": visit, "start_hour": 17 })).await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "slot_full"), "{r}");
}

/// Joins a waiting entry for `studio` at `visit`/`hour` straight in the table (the waitlist route is closed while
/// consult-first is on).
async fn wait_at(pool: &PgPool, user: Uuid, visit: NaiveDate, hour: i16) -> Uuid {
    sqlx::query_scalar(
        "INSERT INTO waitlist_entries (id, user_id, service_code, visit_date, start_hour, end_hour, body)
         VALUES (gen_random_uuid(), $1, 'studio', $2, $3, $3 + 1, '{}'::jsonb) RETURNING id",
    )
    .bind(user)
    .bind(visit)
    .bind(hour)
    .fetch_one(pool)
    .await
    .expect("entry")
}

async fn entry_status(pool: &PgPool, id: Uuid) -> String {
    sqlx::query_scalar("SELECT status FROM waitlist_entries WHERE id = $1")
        .bind(id)
        .fetch_one(pool)
        .await
        .expect("status")
}

#[sqlx::test(migrations = "../../migrations")]
async fn the_waitlist_is_closed_while_consult_first_is_on(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0036").await;
    let visit = weekday_in(7);
    let (st, r) = call(
        &e.app,
        "POST",
        "/v1/waitlist",
        Some(c.token.as_str()),
        Some(json!({ "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9, "visit_notes": {} })),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "consultation_required"), "{r}");
    // A seat freed at 9 is offered to a waiter for 9 only; a waiter for 10 keeps waiting.
    let at_nine = wait_at(&e.pool, c.user, visit, 9).await;
    let at_ten = wait_at(&e.pool, c.user, visit, 10).await;
    let id = paid_booking(&e, &c, visit, None).await;
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK, "{r}");
    assert_eq!(entry_status(&e.pool, at_nine).await, "waiting", "no offer while consult-first is on");
    assert_eq!(entry_status(&e.pool, at_ten).await, "waiting");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_freed_seat_is_offered_to_the_waiter_for_its_slot_when_consult_first_is_off(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0037").await;
    let visit = weekday_in(7);
    let (st, r) = call(
        &e.app,
        "PUT",
        "/v1/admin/settings/business",
        Some(e.admin.as_str()),
        Some(json!({ "values": { "consult_first": false } })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{r}");
    let at_nine = wait_at(&e.pool, c.user, visit, 9).await;
    let at_ten = wait_at(&e.pool, c.user, visit, 10).await;
    let (st, b) = request(&e, &c, visit).await;
    assert_eq!(st, StatusCode::OK, "direct booking: {b}");
    let id: Uuid = b["id"].as_str().expect("id").parse().expect("uuid");
    let (st, r) = call(&e.app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK, "{r}");
    assert_eq!(entry_status(&e.pool, at_nine).await, "offered", "the waiter for the freed slot gets the offer");
    assert_eq!(entry_status(&e.pool, at_ten).await, "waiting", "another slot's waiter does not");
}

#[sqlx::test(migrations = "../../migrations")]
async fn partners_are_offered_no_jobs_while_consult_first_is_on(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0040").await;
    let id = paid_booking(&e, &c, weekday_in(7), None).await;
    let (pro, _) = verified_pro(&e.app, &e.pool, "010-7100-0041").await;
    let (st, feed) = call(&e.app, "GET", "/v1/partner/jobs?kind=direct", Some(pro.as_str()), None).await;
    assert_eq!((st, feed.clone()), (StatusCode::OK, json!([])), "{feed}");
    let (st, feed) = call(&e.app, "GET", "/v1/partner/jobs?kind=quote&include_closed=true", Some(pro.as_str()), None).await;
    assert_eq!((st, feed.clone()), (StatusCode::OK, json!([])), "{feed}");
    let (st, _) = call(&e.app, "GET", &format!("/v1/partner/jobs/{id}"), Some(pro.as_str()), None).await;
    assert_eq!(st, StatusCode::NOT_FOUND);
    let (st, _) = call(&e.app, "POST", &format!("/v1/partner/jobs/{id}/accept"), Some(pro.as_str()), None).await;
    assert_eq!(st, StatusCode::NOT_FOUND);
    let open = request_id(&e, &c, weekday_in(8)).await;
    let (st, r) = call(
        &e.app,
        "POST",
        &format!("/v1/partner/jobs/{open}/quote"),
        Some(pro.as_str()),
        Some(json!({ "amount": 50_000 })),
    )
    .await;
    assert_eq!((st, code(&r)), (StatusCode::CONFLICT, "request_closed"), "{r}");
    let (status, pro_id): (i16, Option<Uuid>) = sqlx::query_as("SELECT status, pro_id FROM bookings WHERE id = $1")
        .bind(id)
        .fetch_one(&e.pool)
        .await
        .expect("row");
    assert_eq!((status, pro_id), (1, None), "still the desk's");

    // The owner switching consult-first off opens the feed again: the gate is the setting, not the edition.
    let (st, doc) = put_business(&e, json!({ "consult_first": false })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    let (st, feed) = call(&e.app, "GET", "/v1/partner/jobs?kind=direct", Some(pro.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{feed}");
    assert!(feed.as_array().expect("list").iter().any(|j| j["id"] == json!(id)), "{feed}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn the_console_list_filters_by_consult_stage(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0042").await;
    let asked = request_id(&e, &c, weekday_in(6)).await;
    let priced = request_id(&e, &c, weekday_in(6)).await;
    send_ok(&e, priced, 45_000, weekday_in(7), 10).await;
    let paid = paid_booking(&e, &c, weekday_in(7), None).await;
    let ids = |rows: &Value| -> Vec<String> {
        rows.as_array()
            .expect("rows")
            .iter()
            .map(|r| r["id"].as_str().expect("id").to_owned())
            .collect()
    };
    for (stage, want) in [("consult", asked), ("requested", priced), ("paid", paid)] {
        let (st, rows) = call(&e.app, "GET", &format!("/v1/admin/bookings?stage={stage}"), Some(e.desk.as_str()), None).await;
        assert_eq!(st, StatusCode::OK, "{rows}");
        assert_eq!(ids(&rows), vec![want.to_string()], "{stage}: {rows}");
    }
    let (st, rows) = call(&e.app, "GET", "/v1/admin/bookings", Some(e.desk.as_str()), None).await;
    assert_eq!((st, ids(&rows).len()), (StatusCode::OK, 3), "{rows}");
    // The paid-visits calendar also counts a finished visit; a finished visit is no longer "paid".
    sqlx::query("UPDATE bookings SET status = 3 WHERE id = $1")
        .bind(paid)
        .execute(&e.pool)
        .await
        .expect("done");
    let (st, rows) = call(&e.app, "GET", "/v1/admin/bookings?stage=visits", Some(e.desk.as_str()), None).await;
    assert_eq!((st, ids(&rows)), (StatusCode::OK, vec![paid.to_string()]), "{rows}");
    let (st, rows) = call(&e.app, "GET", "/v1/admin/bookings?stage=paid", Some(e.desk.as_str()), None).await;
    assert_eq!((st, ids(&rows).len()), (StatusCode::OK, 0), "{rows}");
    let (st, r) = call(&e.app, "GET", "/v1/admin/bookings?stage=assigned", Some(e.desk.as_str()), None).await;
    assert_eq!((st, code(&r)), (StatusCode::BAD_REQUEST, "invalid_stage"), "{r}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_no_show_job_goes_back_to_staff_while_consult_first_is_on(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0043").await;
    let id = paid_booking(&e, &c, weekday_in(7), None).await;
    // Staff gave the job to a partner by hand; another matching partner is free.
    let (_, first) = verified_pro(&e.app, &e.pool, "010-7100-0044").await;
    let (_, _other) = verified_pro(&e.app, &e.pool, "010-7100-0045").await;
    sqlx::query("UPDATE bookings SET status = 2, pro_id = $2 WHERE id = $1")
        .bind(id)
        .bind(first)
        .execute(&e.pool)
        .await
        .expect("assigned by hand");
    let err = api::noshow::reassign(&e.state, id, 0).await.expect_err("no automatic offer");
    assert!(matches!(err, api::error::ApiError::Conflict("reassign_by_hand")), "{err:?}");
    let pro: Option<Uuid> = sqlx::query_scalar("SELECT pro_id FROM bookings WHERE id = $1")
        .bind(id)
        .fetch_one(&e.pool)
        .await
        .expect("row");
    assert_eq!(pro, Some(first), "the job stays with staff to move by hand");
}

/// Migrated from Dahae (`pre_v1`, visit already past): a priced request keeps its 48 hour deadline and an unpriced one is
/// not closed. Neither is cancelled by the pass; once its own deadline passes the priced one is expired as before.
#[sqlx::test(migrations = "../../migrations")]
async fn a_pre_v1_request_with_a_past_visit_is_not_cancelled_by_the_pass(pool: PgPool) {
    let e = env(pool).await;
    let c = customer(&e.app, &e.pool, "010-7100-0040").await;
    let priced = request_id(&e, &c, weekday_in(5)).await;
    send_ok(&e, priced, 45_000, weekday_in(7), 9).await;
    let unpriced = request_id(&e, &c, weekday_in(5)).await;
    for id in [priced, unpriced] {
        exec(
            &e.pool,
            "UPDATE bookings SET pre_v1 = TRUE, visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date - 1, start_hour = 9 WHERE id = $1",
            id,
        )
        .await;
    }
    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() + interval '48 hours' WHERE id = $1", priced).await;

    assert_eq!(
        consult::expire_payment_requests(&e.state).await.expect("expire"),
        0,
        "the deadline has not passed"
    );
    assert_eq!(
        consult::close_stale_requests(&e.state).await.expect("close"),
        0,
        "pre-V1 requests are not closed"
    );
    assert_eq!(consult::pass(&e.state).await.expect("pass"), 0);
    assert_eq!(booking(&e, &c, priced).await["status"], 0);
    assert_eq!(booking(&e, &c, unpriced).await["status"], 0);

    exec(&e.pool, "UPDATE bookings SET pay_due_at = now() - interval '1 minute' WHERE id = $1", priced).await;
    assert_eq!(
        consult::expire_payment_requests(&e.state).await.expect("expire"),
        1,
        "its own deadline still cancels it"
    );
    assert_eq!(booking(&e, &c, priced).await["status"], -1);
    assert_eq!(booking(&e, &c, unpriced).await["status"], 0);
}

/// Owner setting deposit_mode percent: the request asks for the share, a coupon comes off the 잔금 first, the visit is
/// completed the next day with a 잔금 card and notice, and the 잔금 paid with the saved card adds its chat line.
#[sqlx::test(migrations = "../../migrations")]
async fn deposit_mode_percent_takes_the_deposit_then_asks_for_the_balance_after_the_work(pool: PgPool) {
    let e = env(pool).await;
    let (st, doc) = put_business(&e, json!({ "deposit_mode": "percent", "deposit_percent": 10 })).await;
    assert_eq!(st, StatusCode::OK, "{doc}");
    let c = customer(&e.app, &e.pool, "010-7100-0091").await;
    let id = request_id(&e, &c, weekday_in(5)).await;
    let msg = send_ok(&e, id, 50_000, weekday_in(9), 10).await;
    assert_eq!(
        (msg["body"]["deposit"].as_i64(), msg["body"]["balance"].as_i64(), msg["body"]["full"].as_bool()),
        (Some(5_000), Some(45_000), Some(false)),
        "{msg}"
    );
    let cp = coupon(&e.pool, c.user, 5_000).await;
    let (st, b) = choose_coupon(&e, &c, id, Some(cp)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!(
        (b["deposit"].as_i64(), b["discount"].as_i64()),
        (Some(5_000), Some(5_000)),
        "the 잔금 drops first"
    );
    let (st, paid) = pay(&e, &c, &b, &msg).await;
    assert_eq!(st, StatusCode::OK, "{paid}");
    assert_eq!((paid["paid_amount"].as_i64(), paid["balance_paid"].as_bool()), (Some(5_000), Some(false)));
    assert_eq!(payments(&e.pool, id).await, [("deposit".to_string(), 5_000, 0, "paid".to_string())]);

    sqlx::query("UPDATE bookings SET visit_date = $2 WHERE id = $1")
        .bind(id)
        .bind(api::util::today_kst() - Duration::days(1))
        .execute(&e.pool)
        .await
        .expect("date");
    assert_eq!(consult::auto_complete_visits(&e.state).await.expect("pass"), 1);
    assert!(system_codes(&e.pool, id).await.contains(&"balance_due".to_string()));
    assert_eq!(notices(&e.pool, c.user, "booking.balance_due").await, 1);
    let (st, done) = call(
        &e.app,
        "POST",
        &format!("/v1/bookings/{id}/balance"),
        Some(c.token.as_str()),
        Some(json!({ "payment_method_id": c.card })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{done}");
    assert_eq!((done["paid_amount"].as_i64(), done["balance_paid"].as_bool()), (Some(45_000), Some(true)));
    assert_eq!(system_codes(&e.pool, id).await.last().map(String::as_str), Some("balance_paid"));
}
