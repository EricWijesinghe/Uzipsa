// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Setup wizard flows: owner account from the one-time code, business profile, integration keys.

mod common;

use api::routes::setup::ensure_setup_code;
use axum::{
    body::Body,
    extract::ConnectInfo,
    http::{Request, StatusCode},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use common::call;
use hmac::{Hmac, KeyInit, Mac};
use serde_json::{Value, json};
use sqlx::PgPool;
use std::net::SocketAddr;
use tower::ServiceExt;

/// Owner sign-in with the password.
async fn owner_token(app: &axum::Router, db: &PgPool) -> String {
    owner_session(app, db).await.0
}

/// Owner signed in. Returns the access token twice: the second is what the step-up helpers take.
async fn owner_session(app: &axum::Router, _db: &PgPool) -> (String, String) {
    let (st, b) = call(
        app,
        "POST",
        "/v1/auth/staff/login",
        None,
        Some(json!({"email": "owner@test.local", "password": "owner-password-123"})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let token = b["access_token"].as_str().expect("token").to_string();
    (token.clone(), token)
}

/// The owner's step-up token (what entering the password again returns).
async fn owner_code(_db: &PgPool, token: &str) -> String {
    common::stepup_of(token)
}

/// Owner unlock of a saved card, with a step-up.
async fn unlock(app: &axum::Router, _db: &PgPool, token: &str, _same: &str, section: &str) {
    let code = common::stepup_of(token);
    let (st, b) = common::call_owner(app, "POST", &format!("/v1/admin/setup/{section}/unlock"), token, Some(&code), Value::Null).await;
    assert_eq!(st, StatusCode::OK, "{b}");
}

async fn create_owner(app: &axum::Router, code: &str) -> (StatusCode, Value) {
    call(
        app,
        "POST",
        "/v1/setup/admin",
        None,
        Some(json!({"code": code, "email": "Owner@Test.local", "name": "사장님", "password": "owner-password-123"})),
    )
    .await
}

#[sqlx::test(migrations = "../../migrations")]
async fn first_owner_needs_the_setup_code_and_only_one_can_be_created(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], true);

    let (st, _) = create_owner(&app, "WRONG2345678").await;
    assert_eq!(st, StatusCode::FORBIDDEN);
    let (st, b) = create_owner(&app, "abcd-2345-efgh").await;
    assert_eq!(st, StatusCode::OK, "code is case and dash insensitive: {b}");
    let (st, _) = create_owner(&app, "abcd-2345-efgh").await;
    assert_eq!(st, StatusCode::CONFLICT, "second owner refused");

    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], false);
    owner_token(&app, &pool).await;
}

#[sqlx::test(migrations = "../../migrations")]
async fn installer_setup_code_expires_after_seven_days(pool: PgPool) {
    let now = chrono::Utc::now().timestamp();
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), Some(now - 7 * 24 * 3600 - 1))
        .await
        .expect("code");
    let app = common::app(pool.clone());
    let (st, b) = create_owner(&app, "ABCD2345EFGH").await;
    assert_eq!(st, StatusCode::GONE, "expired code refused even when correct: {b}");
    assert_eq!(b["error"]["code"], "setup_code_expired", "the owner is told the code expired: {b}");
    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], true, "expired code does not create the owner");
}

#[sqlx::test(migrations = "../../migrations")]
async fn wrong_code_after_expiry_still_says_wrong(pool: PgPool) {
    let now = chrono::Utc::now().timestamp();
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), Some(now - 7 * 24 * 3600 - 1))
        .await
        .expect("code");
    let app = common::app(pool.clone());
    let (st, b) = create_owner(&app, "WRONG2345EFG").await;
    assert_eq!(
        st,
        StatusCode::FORBIDDEN,
        "a wrong guess gets the same answer whether or not the code expired: {b}"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn code_stops_working_once_the_owner_exists(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    let (st, b) = create_owner(&app, "ABCD2345EFGH").await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (st, b) = create_owner(&app, "ABCD2345EFGH").await;
    assert_eq!(st, StatusCode::CONFLICT, "second owner is refused: {b}");
    ensure_setup_code(&pool, Some("ZZZZ2345EFGH"), None).await.expect("no-op once staff exist");
    let (st, _) = create_owner(&app, "ZZZZ2345EFGH").await;
    assert_eq!(st, StatusCode::CONFLICT, "a new installer code cannot create a second owner");
}

/// `demo load` adds two inactive sample staff. They are not a real account, so a demo-only install still asks for
/// its owner, gets a setup code and can create it; once the owner exists, setup is closed as usual.
#[sqlx::test(migrations = "../../migrations")]
async fn demo_staff_alone_do_not_close_setup(pool: PgPool) {
    let mut config = common::test_config();
    config.upload_dir = std::env::temp_dir().join(format!("setup-demo-{}", rand::random::<u64>()));
    common::seed_catalog(&pool).await;
    api::demo::load(&pool, &config, false).await.expect("demo load");
    let demo_staff: i64 = sqlx::query_scalar("SELECT count(*) FROM staff").fetch_one(&pool).await.unwrap();
    assert!(demo_staff > 0, "demo load adds staff rows");

    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], true, "demo staff alone: the owner is still to be created");
    let (st, b) = create_owner(&app, "ABCD2345EFGH").await;
    assert_eq!(st, StatusCode::OK, "{b}");

    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], false);
    ensure_setup_code(&pool, Some("ZZZZ2345EFGH"), None).await.expect("no-op once the owner exists");
    let (st, _) = create_owner(&app, "ZZZZ2345EFGH").await;
    assert_eq!(st, StatusCode::CONFLICT, "the real owner can never be replaced through setup");
    owner_token(&app, &pool).await;
    let _ = std::fs::remove_dir_all(&config.upload_dir);
}

/// A real owner blocks setup even while deactivated, and even with demo rows around.
#[sqlx::test(migrations = "../../migrations")]
async fn an_inactive_real_owner_still_closes_setup(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    let (st, b) = create_owner(&app, "ABCD2345EFGH").await;
    assert_eq!(st, StatusCode::OK, "{b}");
    sqlx::query("UPDATE staff SET active = FALSE").execute(&pool).await.unwrap();
    ensure_setup_code(&pool, Some("ZZZZ2345EFGH"), None).await.expect("code");
    let (_, s) = call(&app, "GET", "/v1/setup", None, None).await;
    assert_eq!(s["needs_admin"], false);
    let (st, _) = create_owner(&app, "ZZZZ2345EFGH").await;
    assert_eq!(st, StatusCode::CONFLICT);
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_saves_business_and_keys_secrets_come_back_masked(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (token, secret) = owner_session(&app, &pool).await;
    let t = Some(token.as_str());

    let (st, b) = call(
        &app,
        "PUT",
        "/v1/admin/setup/business",
        t,
        Some(json!({"name": "다해", "primary_color": "#3b5bfd", "company": {"hosting_provider": "예시호스팅(주)"}})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (_, brand) = call(&app, "GET", "/v1/brand", None, None).await;
    assert_eq!(brand["name"], "다해");
    assert_eq!(brand["primary_color"], "#3B5BFD");
    assert_eq!(brand["company"]["hosting_provider"], "예시호스팅(주)", "seller details are public");

    let code = owner_code(&pool, &secret).await;
    let (st, b) = common::call_owner(
        &app,
        "PUT",
        "/v1/admin/setup/tosspayments",
        &token,
        Some(&code),
        json!({"client_key": "test_ck_one0001"}),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "secret is required: {b}");
    // The refused save above spent the owner step-up, so the next save takes a fresh one.
    let code = owner_code(&pool, &secret).await;
    let keys = json!({"client_key": "test_ck_one0001", "secret_key": "test_sk_secret9876"});
    let (st, card) = common::call_owner(&app, "PUT", "/v1/admin/setup/tosspayments", &token, Some(&code), keys).await;
    assert_eq!(st, StatusCode::OK, "{card}");
    assert_eq!(card["source"], "console");
    let secret_key = card["fields"].as_array().unwrap().iter().find(|f| f["name"] == "secret_key").unwrap();
    assert_eq!(secret_key["preview"], "••••", "a secret shows no part of its value");
    let raw: String = sqlx::query_scalar("SELECT secret FROM integration_settings WHERE section = 'tosspayments'")
        .fetch_one(&pool)
        .await
        .unwrap();
    assert!(!raw.contains("test_sk_secret9876"), "stored encrypted");

    // Blank secret keeps the saved one; the client key is public and shows in full.
    unlock(&app, &pool, &token, &secret, "tosspayments").await;
    let (st, _) = call(
        &app,
        "PUT",
        "/v1/admin/setup/tosspayments",
        t,
        Some(json!({"client_key": "test_ck_two0002", "secret_key": ""})),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    let (_, all) = call(&app, "GET", "/v1/admin/setup", t, None).await;
    let toss = all["integrations"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["code"] == "tosspayments")
        .unwrap()
        .clone();
    assert_eq!(toss["fields"][0]["preview"], "test_ck_two0002", "the client key is public and shows in full");
    assert_eq!(toss["fields"][1]["set"], true);
    assert!(
        all["integrations"].as_array().unwrap().iter().all(|c| c["code"] != "portone"),
        "Toss is the only payment card"
    );
    let (st, _) = call(&app, "PUT", "/v1/admin/setup/portone", t, Some(json!({"store_id": "store-1"}))).await;
    assert_eq!(st, StatusCode::NOT_FOUND, "no PortOne card to save");

    unlock(&app, &pool, &token, &secret, "tosspayments").await;
    let (st, _) = call(&app, "DELETE", "/v1/admin/setup/tosspayments", t, None).await;
    assert_eq!(st, StatusCode::OK);
    let (_, all) = call(&app, "GET", "/v1/admin/setup", t, None).await;
    let toss = all["integrations"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["code"] == "tosspayments")
        .unwrap()
        .clone();
    assert_eq!(toss["source"], "none");
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_key_prefix_sets_the_wizard_mode_and_the_key_stays_masked(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (token, secret) = owner_session(&app, &pool).await;
    let t = Some(token.as_str());

    // Manual payouts leave Toss off, so no owner step-up is asked for here.
    let (st, test) = call(
        &app,
        "PUT",
        "/v1/admin/setup/payout",
        t,
        Some(json!({"mode": "manual", "secret_key": "test_sk_abcdef1234"})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{test}");
    assert_eq!(test["mode"], "test");
    assert!(!test.to_string().contains("test_sk_abcdef1234"), "the key itself is never returned");
    let preview = test["fields"].as_array().unwrap().iter().find(|f| f["name"] == "secret_key").unwrap()["preview"].clone();
    assert_eq!(preview, "••••");

    unlock(&app, &pool, &token, &secret, "payout").await;
    let (st, live) = call(&app, "PUT", "/v1/admin/setup/payout", t, Some(json!({"secret_key": "live_sk_zz9876"}))).await;
    assert_eq!(st, StatusCode::OK, "{live}");
    assert_eq!(live["mode"], "live");

    unlock(&app, &pool, &token, &secret, "payout").await;
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/payout", t, Some(json!({"secret_key": "sk_plain_no_mode"}))).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!(b["mode"], Value::Null, "an unknown prefix has no mode");

    let (_, all) = call(&app, "GET", "/v1/admin/setup", t, None).await;
    assert!(
        all["integrations"].as_array().unwrap().iter().all(|c| c["code"] != "portone"),
        "no PortOne card"
    );
}

/// A paid Toss payment made with keys of `mode` (None: the keys saved now), refundable for a year.
async fn toss_paid(db: &PgPool, mode: Option<&str>) {
    common::seed_catalog(db).await;
    let user: uuid::Uuid = sqlx::query_scalar("INSERT INTO users (phone, name) VALUES ('01070000077', 'mode') RETURNING id")
        .fetch_one(db)
        .await
        .expect("user");
    let booking: uuid::Uuid = sqlx::query_scalar(
        "INSERT INTO bookings (number, user_id, service_code, address, district_code, visit_date, start_hour, status, final_price, list_price, discount)
         VALUES ('BKM-1', $1, 'studio', '{}'::jsonb, '11680', '2026-03-15', 10, 1, 50000, 50000, 0) RETURNING id",
    )
    .bind(user)
    .fetch_one(db)
    .await
    .expect("booking");
    sqlx::query(
        "INSERT INTO payments (booking_id, amount, kind, status, provider, provider_tx_id, idempotency_key, provider_mode)
         VALUES ($1, 50000, 'full', 'paid', 'tosspayments', 'km-order-1', 'km-order-1', $2)",
    )
    .bind(booking)
    .bind(mode)
    .execute(db)
    .await
    .expect("payment");
}

/// Saves the payment card as the owner's first save (password step-up), then unlocks it for the next save.
async fn saved_toss_card(app: &axum::Router, pool: &PgPool, keys: Value) -> (String, String) {
    let (token, secret) = owner_session(app, pool).await;
    let code = owner_code(pool, &secret).await;
    let (st, b) = common::call_owner(app, "PUT", "/v1/admin/setup/tosspayments", &token, Some(&code), keys).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    unlock(app, pool, &token, &secret, "tosspayments").await;
    (token, secret)
}

#[sqlx::test(migrations = "../../migrations")]
async fn test_keys_move_to_live_keys_with_only_test_payments_and_the_stale_billing_keys_go(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let keys = json!({"client_key": "test_ck_km1", "secret_key": "test_sk_km1", "billing_client_key": "test_ck_kmb1", "billing_secret_key": "test_sk_kmb1"});
    let (token, _) = saved_toss_card(&app, &pool, keys).await;
    toss_paid(&pool, None).await;
    let live = json!({"client_key": "live_ck_km1", "secret_key": "live_sk_km1"});
    let (st, card) = call(&app, "PUT", "/v1/admin/setup/tosspayments", Some(&token), Some(live)).await;
    assert_eq!(st, StatusCode::OK, "{card}");
    assert_eq!(card["mode"], "live", "the card shows the live mode at once");
    let billing = card["fields"]
        .as_array()
        .unwrap()
        .iter()
        .find(|f| f["name"] == "billing_secret_key")
        .unwrap()
        .clone();
    assert_eq!(billing["set"], false, "test billing keys cannot work beside live keys: {card}");
    let mode: Option<String> = sqlx::query_scalar("SELECT provider_mode FROM payments WHERE provider_tx_id = 'km-order-1'")
        .fetch_one(&pool)
        .await
        .unwrap();
    assert_eq!(
        mode.as_deref(),
        Some("test"),
        "the payment made before the move keeps the mode of the key that made it"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn live_keys_of_another_merchant_or_back_to_test_keys_are_still_refused(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (token, _) = saved_toss_card(&app, &pool, json!({"client_key": "live_ck_km2", "secret_key": "live_sk_km2"})).await;
    toss_paid(&pool, None).await;
    let other = json!({"client_key": "live_ck_other", "secret_key": "live_sk_other"});
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/tosspayments", Some(&token), Some(other)).await;
    assert_eq!(
        (st, b["error"]["code"].clone()),
        (StatusCode::CONFLICT, json!("gateway_account_changed")),
        "{b}"
    );
    let test = json!({"client_key": "test_ck_km2", "secret_key": "test_sk_km2"});
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/tosspayments", Some(&token), Some(test)).await;
    assert_eq!(
        (st, b["error"]["code"].clone()),
        (StatusCode::CONFLICT, json!("gateway_account_changed")),
        "{b}"
    );
}

/// 64 hex characters, the shape of a Toss 보안 키. Only ever a test value.
const SECURITY_KEY: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
const TOSS_BODY: &str = r#"{"eventType":"payout.changed","entityBody":{"id":"p1"}}"#;

/// `tosspayments-webhook-signature` as Toss sends it: HMAC-SHA256 over `{body}:{transmission-time}`.
fn toss_signature(key: &str, time: &str, body: &str) -> String {
    let mut mac = Hmac::<sha2::Sha256>::new_from_slice(key.as_bytes()).expect("key");
    mac.update(body.as_bytes());
    mac.update(b":");
    mac.update(time.as_bytes());
    format!("v1:{}", STANDARD.encode(mac.finalize().into_bytes()))
}

/// POSTs a raw Toss webhook through the router and returns only the status.
async fn toss_hook(app: &axum::Router, time: &str, signature: &str, body: &str) -> StatusCode {
    let mut req = Request::builder()
        .method("POST")
        .uri("/v1/webhooks/toss")
        .header("content-type", "application/json")
        .header("tosspayments-webhook-transmission-time", time)
        .header("tosspayments-webhook-signature", signature)
        .body(Body::from(body.to_string()))
        .expect("request");
    req.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    app.clone().oneshot(req).await.expect("router is infallible").status()
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_webhook_checks_the_signature_once_a_security_key_is_saved(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    let time = "1800000000";
    assert_eq!(
        toss_hook(&app, time, "", TOSS_BODY).await,
        StatusCode::OK,
        "dev mode without a key accepts unsigned smoke events"
    );

    create_owner(&app, "ABCD2345EFGH").await;
    let t = owner_token(&app, &pool).await;
    let (st, b) = call(
        &app,
        "PUT",
        "/v1/admin/setup/payout",
        Some(t.as_str()),
        Some(json!({"mode": "manual", "security_key": SECURITY_KEY})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");

    assert_eq!(
        toss_hook(&app, time, "", TOSS_BODY).await,
        StatusCode::UNAUTHORIZED,
        "unsigned event refused once a key exists"
    );
    assert_eq!(toss_hook(&app, time, "v1:AAAA", TOSS_BODY).await, StatusCode::UNAUTHORIZED, "made-up signature");
    let wrong_key = toss_signature("not-the-security-key", time, TOSS_BODY);
    assert_eq!(
        toss_hook(&app, time, &wrong_key, TOSS_BODY).await,
        StatusCode::UNAUTHORIZED,
        "signed with another key"
    );
    let signed = toss_signature(SECURITY_KEY, time, TOSS_BODY);
    assert_eq!(
        toss_hook(&app, time, &signed, r#"{"eventType":"payout.changed"}"#).await,
        StatusCode::UNAUTHORIZED,
        "body changed after signing"
    );
    assert_eq!(
        toss_hook(&app, "1800000001", &signed, TOSS_BODY).await,
        StatusCode::UNAUTHORIZED,
        "transmission time changed"
    );
    assert_eq!(
        toss_hook(&app, time, &signed, TOSS_BODY).await,
        StatusCode::OK,
        "a correct signature is accepted"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_webhook_is_unavailable_outside_dev_mode_without_a_key(pool: PgPool) {
    let app = common::prod_app_gateways(pool.clone(), "http://127.0.0.1:9").await.app;
    let signed = toss_signature(SECURITY_KEY, "1800000000", TOSS_BODY);
    assert_eq!(toss_hook(&app, "1800000000", &signed, TOSS_BODY).await, StatusCode::SERVICE_UNAVAILABLE);
}

#[sqlx::test(migrations = "../../migrations")]
async fn customer_cannot_read_setup(pool: PgPool) {
    let app = common::app(pool.clone());
    let (token, _) = common::login(&app, "010-5000-0900", "customer").await;
    let (st, _) = call(&app, "GET", "/v1/admin/setup", Some(token.as_str()), None).await;
    assert_eq!(st, StatusCode::FORBIDDEN);
}

#[sqlx::test(migrations = "../../migrations")]
async fn review_samples_seed_two_bookings_once_and_only_while_active(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    common::seed_catalog(&pool).await;
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (t, secret) = owner_session(&app, &pool).await;
    let body = json!({"phone": "010-9999-0001", "code": "123456"});
    let (st, b) = put_review(&app, &pool, &t, &secret, body.clone()).await;
    assert_eq!((st, b["samples"].as_i64()), (StatusCode::OK, Some(2)), "{b}");
    let (st, b) = put_review(&app, &pool, &t, &secret, body).await;
    assert_eq!((st, b["samples"].as_i64()), (StatusCode::OK, Some(0)), "saving again adds no samples: {b}");
    let n: i64 = sqlx::query_scalar("SELECT count(*) FROM bookings").fetch_one(&pool).await.expect("count");
    assert_eq!(n, 2);
}

#[sqlx::test(migrations = "../../migrations")]
async fn review_account_signs_in_through_the_owner_gate_and_no_sms_code_is_echoed(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (t, secret) = owner_session(&app, &pool).await;
    let (st, b) = put_review(&app, &pool, &t, &secret, json!({"phone": "010-9999-0001", "code": "123456", "days": 7})).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (st, _) = put_review(&app, &pool, &t, &secret, json!({"phone": "010-9999-0001", "code": "12ab"})).await;
    assert_eq!(st, StatusCode::BAD_REQUEST);

    let (_, sent) = call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": "010-9999-0001"}))).await;
    assert!(sent.get("dev_code").is_none_or(Value::is_null), "fixed code is never echoed: {sent}");
    let (st, b) = call(
        &app,
        "POST",
        "/v1/auth/verify",
        None,
        Some(json!({"phone": "010-9999-0001", "code": "123456", "audience": "customer", "consents": common::required_consents()})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");

    let (st, b) = common::call_owner(&app, "DELETE", "/v1/admin/setup/review", &t, None, Value::Null).await;
    assert_eq!(
        (st, &b["error"]["code"]),
        (StatusCode::FORBIDDEN, &json!("stepup_required")),
        "switching off needs the owner step-up too: {b}"
    );
    let code = owner_code(&pool, &secret).await;
    let (st, b) = common::call_owner(&app, "DELETE", "/v1/admin/setup/review", &t, Some(&code), Value::Null).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": "010-9999-0001"}))).await;
    let (st, _) = call(
        &app,
        "POST",
        "/v1/auth/verify",
        None,
        Some(json!({"phone": "010-9999-0001", "code": "123456", "audience": "customer"})),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "switched off: the fixed code no longer works");
}

/// PUT /setup/review with a fresh owner step-up.
async fn put_review(app: &axum::Router, db: &PgPool, token: &str, secret: &str, body: Value) -> (StatusCode, Value) {
    let code = owner_code(db, secret).await;
    common::call_owner(app, "PUT", "/v1/admin/setup/review", token, Some(&code), body).await
}

#[sqlx::test(migrations = "../../migrations")]
async fn review_login_needs_the_owner_step_up_and_refuses_a_phone_someone_already_holds(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (t, secret) = owner_session(&app, &pool).await;
    let free = json!({"phone": "010-9999-0001", "code": "123456"});
    let (st, b) = common::call_owner(&app, "PUT", "/v1/admin/setup/review", &t, None, free.clone()).await;
    assert_eq!((st, &b["error"]["code"]), (StatusCode::FORBIDDEN, &json!("stepup_required")), "{b}");

    common::login(&app, "010-5000-0901", "customer").await;
    let (_, pro) = common::verified_pro(&app, &pool, "010-5000-0902").await;
    sqlx::query("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'Member', '01050000903', 'member', 'active')")
        .bind(pro)
        .execute(&pool)
        .await
        .expect("member");
    sqlx::query("UPDATE staff SET phone = '01050000904' WHERE email = 'owner@test.local'")
        .execute(&pool)
        .await
        .expect("staff phone");
    for phone in ["010-5000-0901", "010-5000-0902", "010-5000-0903", "010-5000-0904"] {
        let (st, b) = put_review(&app, &pool, &t, &secret, json!({"phone": phone, "code": "123456"})).await;
        assert_eq!((st, &b["error"]["code"]), (StatusCode::CONFLICT, &json!("phone_in_use")), "{phone}: {b}");
    }
    let n: i64 = sqlx::query_scalar("SELECT count(*) FROM settings WHERE key = 'review_account'")
        .fetch_one(&pool)
        .await
        .expect("count");
    assert_eq!(n, 0, "a refused phone stores no review login");

    let (st, b) = put_review(&app, &pool, &t, &secret, free.clone()).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (st, b) = put_review(&app, &pool, &t, &secret, free).await;
    assert_eq!(st, StatusCode::OK, "the review account's own row is not a conflict: {b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn only_the_owner_can_switch_the_review_login_on_or_off(pool: PgPool) {
    let app = common::app(pool.clone());
    // A non-owner admin: role admin, is_owner false.
    let (admin, _) = common::staff_token(&pool, api::auth::Role::StaffAdmin).await;
    let body = json!({"phone": "010-9999-0001", "code": "123456"});
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/review", Some(admin.as_str()), Some(body)).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{b}");
    let (st, b) = call(&app, "DELETE", "/v1/admin/setup/review", Some(admin.as_str()), None).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{b}");
    let n: i64 = sqlx::query_scalar("SELECT count(*) FROM settings WHERE key = 'review_account'")
        .fetch_one(&pool)
        .await
        .expect("count");
    assert_eq!(n, 0, "a refused call stores no review login");
}

/// Writes a saved card straight into the settings table (locked, as the console leaves it after a save).
async fn save_card_row(db: &PgPool, section: &str, values: Value) {
    let by: uuid::Uuid = sqlx::query_scalar("SELECT id FROM staff LIMIT 1").fetch_one(db).await.expect("owner");
    let enc = api::crypto::encrypt(&common::test_config().data_key, api::crypto::aad::INTEGRATION, &values.to_string());
    sqlx::query("INSERT INTO integration_settings (section, secret, updated_by) VALUES ($1, $2, $3)")
        .bind(section)
        .bind(enc)
        .bind(by)
        .execute(db)
        .await
        .expect("card");
}

#[sqlx::test(migrations = "../../migrations")]
async fn open_toss_transfer_refuses_manual_switch_and_card_clear_until_it_settles(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (token, secret) = owner_session(&app, &pool).await;
    let t = Some(token.as_str());
    save_card_row(
        &pool,
        "payout",
        json!({"mode": "toss", "secret_key": "live_sk_zz9876", "security_key": SECURITY_KEY}),
    )
    .await;
    let pro: uuid::Uuid =
        sqlx::query_scalar("INSERT INTO pros (phone, name, team_name, status) VALUES ('01073000101', 'pro', 'team', 'verified') RETURNING id")
            .fetch_one(&pool)
            .await
            .expect("pro");
    let batch: uuid::Uuid = sqlx::query_scalar(
        "INSERT INTO payouts (pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4, provider_transfer_id, attempts)
         VALUES ($1, '2026-11-10', 80000, 1, 'toss', 'sent', 'x', 'x', 'x', '0000', 'tp_open', 1) RETURNING id",
    )
    .bind(pro)
    .fetch_one(&pool)
    .await
    .expect("batch");

    unlock(&app, &pool, &token, &secret, "payout").await;
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/payout", t, Some(json!({"mode": "manual"}))).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::CONFLICT, Some("payout_in_transfer")), "{b}");
    let (st, b) = call(&app, "DELETE", "/v1/admin/setup/payout", t, None).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::CONFLICT, Some("payout_in_transfer")), "{b}");
    let saved: String = sqlx::query_scalar("SELECT secret FROM integration_settings WHERE section = 'payout'")
        .fetch_one(&pool)
        .await
        .expect("row");
    let saved = api::crypto::decrypt(&common::test_config().data_key, api::crypto::aad::INTEGRATION, &saved).expect("decrypt");
    assert!(saved.contains("live_sk_zz9876"), "the card is unchanged while the transfer is open");

    sqlx::query("UPDATE payouts SET state = 'paid', provider_transfer_id = 'tp_open' WHERE id = $1")
        .bind(batch)
        .execute(&pool)
        .await
        .expect("settle");
    let (st, b) = call(&app, "PUT", "/v1/admin/setup/payout", t, Some(json!({"mode": "manual"}))).await;
    assert_eq!(st, StatusCode::OK, "a settled transfer no longer blocks the switch: {b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_portone_card_saved_by_an_older_release_is_ignored(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (token, _) = owner_session(&app, &pool).await;
    save_card_row(&pool, "portone", json!({"store_id": "store-1", "api_secret": "secret-value-9876"})).await;

    let (st, all) = call(&app, "GET", "/v1/admin/setup", Some(token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{all}");
    assert!(all["integrations"].as_array().unwrap().iter().all(|c| c["code"] != "portone"), "{all}");
    assert!(!all.to_string().contains("store-1"), "nothing of the old card is shown");
    assert_eq!(all["payment_gateways"], json!([]), "the old row takes no payments");
}
/// One verify call on the review number with the fixed code.
async fn verify_fixed(app: &axum::Router, phone: &str, audience: &str) -> (StatusCode, Value) {
    let body = json!({"phone": phone, "code": "123456", "audience": audience, "consents": common::required_consents()});
    call(app, "POST", "/v1/auth/verify", None, Some(body)).await
}

#[sqlx::test(migrations = "../../migrations")]
async fn review_code_signs_in_only_the_review_customer_never_a_later_account(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let app = common::app(pool.clone());
    create_owner(&app, "ABCD2345EFGH").await;
    let (t, secret) = owner_session(&app, &pool).await;
    let phone = "010-9999-0002";
    let (st, b) = put_review(&app, &pool, &t, &secret, json!({"phone": phone, "code": "123456"})).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let clear_codes = || async { sqlx::query("DELETE FROM otp_codes").execute(&pool).await.expect("clear") };

    call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": phone}))).await;
    let (st, b) = verify_fixed(&app, phone, "customer").await;
    assert_eq!(st, StatusCode::OK, "the review customer signs in: {b}");

    call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": phone}))).await;
    let (st, b) = verify_fixed(&app, phone, "partner").await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "the fixed code opens no partner account: {b}");
    clear_codes().await;

    // A team member added on the number after the review login was set, while a fixed code is outstanding.
    call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": phone}))).await;
    let (_, pro) = common::verified_pro(&app, &pool, "010-5000-0911").await;
    sqlx::query("INSERT INTO team_members (pro_id, name, phone, role, invite_status) VALUES ($1, 'Member', '01099990002', 'member', 'active')")
        .bind(pro)
        .execute(&pool)
        .await
        .expect("member");
    let (st, b) = verify_fixed(&app, phone, "partner").await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "the fixed code never signs in the new member: {b}");
    clear_codes().await;

    // From now on the number gets a real code, like any other.
    let (st, sent) = call(&app, "POST", "/v1/auth/otp", None, Some(json!({"phone": phone}))).await;
    assert_eq!(st, StatusCode::OK, "{sent}");
    assert!(sent["dev_code"].is_string(), "a real holder gets a real code: {sent}");
    let (st, b) = verify_fixed(&app, phone, "partner").await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn aws_template_bucket_shows_as_automatic_until_the_card_is_saved(pool: PgPool) {
    ensure_setup_code(&pool, Some("ABCD2345EFGH"), None).await.expect("code");
    let mut cfg = common::test_config();
    cfg.instance_backup = api::integrations::S3Config::instance_role("dahae-main-backupbucket-1a2b", "ap-northeast-2");
    let app = api::routes::router(api::build_state(pool.clone(), cfg).expect("state"));
    create_owner(&app, "ABCD2345EFGH").await;
    let token = owner_token(&app, &pool).await;
    let (_, all) = call(&app, "GET", "/v1/admin/setup", Some(token.as_str()), None).await;
    let backup = all["integrations"].as_array().unwrap().iter().find(|c| c["code"] == "backup").unwrap().clone();
    assert_eq!(backup["source"], "aws_role");
    assert_eq!(backup["configured"], true);
}
