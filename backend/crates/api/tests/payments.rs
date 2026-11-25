// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Payment method offer: a method is listed to customers only when an admin switched it on and Toss Payments
//! takes payments, a checkout for an unserved method is refused before any row exists, and the admin list cannot
//! be saved empty. Needs DATABASE_URL (sqlx::test).

mod common;

use api::auth::Role;
use axum::{Router, http::StatusCode};
use common::{Customer, app, call, customer, prod_app_toss, seed_catalog, staff_token};
use serde_json::{Value, json};
use sqlx::PgPool;

/// Codes listed by `GET /v1/payments/methods` to an app that opens Toss pages.
async fn offered(app: &Router) -> Vec<String> {
    offered_to(app, "?gateways=tosspayments").await
}

async fn offered_to(app: &Router, query: &str) -> Vec<String> {
    let (st, body) = call(app, "GET", &format!("/v1/payments/methods{query}"), None, None).await;
    assert_eq!(st, StatusCode::OK, "{body}");
    body.as_array()
        .expect("list")
        .iter()
        .map(|m| m["code"].as_str().expect("code").to_string())
        .collect()
}

/// The admin list entry for `code`.
async fn admin_entry(app: &Router, token: &str, code: &str) -> Value {
    let (st, listed) = call(app, "GET", "/v1/admin/payment-methods", Some(token), None).await;
    assert_eq!(st, StatusCode::OK, "{listed}");
    listed
        .as_array()
        .expect("list")
        .iter()
        .find(|m| m["code"] == code)
        .cloned()
        .expect("method listed")
}

fn checkout_body(c: &Customer, method: &str) -> Value {
    let visit = api::util::today_kst() + chrono::Duration::days(10);
    json!({ "kind": "booking", "method": method,
            "booking": { "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9, "visit_notes": {} } })
}

#[sqlx::test(migrations = "../../migrations")]
async fn fake_provider_offers_every_enabled_method_without_keys(pool: PgPool) {
    seed_catalog(&pool).await;
    let (token, _) = staff_token(&pool, Role::StaffAdmin).await;
    let dev = app(pool.clone());
    assert_eq!(offered(&dev).await.len(), 10, "dev fake takes no keys, so a local demo can pay");
    let naver = admin_entry(&dev, &token, "naverpay").await;
    assert_eq!(naver["configured"], true, "{naver}");
    let c = customer(&dev, &pool, "010-7100-0010").await;
    let (st, body) = call(&dev, "POST", "/v1/checkouts", Some(c.token.as_str()), Some(checkout_body(&c, "naverpay"))).await;
    assert_ne!(body["error"]["code"], "payment_method_disabled", "{st} {body}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_serves_every_enabled_method_while_it_is_on(pool: PgPool) {
    seed_catalog(&pool).await;
    let (token, _) = staff_token(&pool, Role::StaffAdmin).await;
    let (base, _toss) = common::toss::start().await;
    let on = prod_app_toss(pool.clone(), &base, true).await;
    assert_eq!(offered(&on.app).await.len(), 10, "the Toss window serves every catalogue method");
    assert!(
        offered_to(&on.app, "").await.is_empty(),
        "an app that cannot open Toss pages is offered nothing"
    );
    let naver = admin_entry(&on.app, &token, "naverpay").await;
    assert_eq!((&naver["configured"], &naver["gateway"]), (&json!(true), &json!("tosspayments")), "{naver}");

    common::set_toss(&on, common::toss::card(false)).await;
    assert!(offered(&on.app).await.is_empty(), "사용 off: no gateway takes payments");
    let naver = admin_entry(&on.app, &token, "naverpay").await;
    assert_eq!(
        (&naver["enabled"], &naver["configured"]),
        (&json!(true), &json!(false)),
        "switched on but unserved: {naver}"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn checkout_for_unconfigured_method_is_refused_without_a_row(pool: PgPool) {
    seed_catalog(&pool).await;
    let dev = app(pool.clone());
    let c = customer(&dev, &pool, "010-7100-0009").await;
    let (base, _toss) = common::toss::start().await;
    let off = prod_app_toss(pool.clone(), &base, false).await;
    let (st, body) = call(&off.app, "POST", "/v1/checkouts", Some(c.token.as_str()), Some(checkout_body(&c, "naverpay"))).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"]["code"], "payment_method_disabled", "{body}");
    let rows: i64 = sqlx::query_scalar("SELECT count(*) FROM checkouts").fetch_one(&pool).await.expect("count");
    assert_eq!(rows, 0, "a refused checkout must not leave a pending row");
}

#[sqlx::test(migrations = "../../migrations")]
async fn admin_cannot_save_an_empty_method_list(pool: PgPool) {
    seed_catalog(&pool).await;
    let (token, _) = staff_token(&pool, Role::StaffAdmin).await;
    let dev = app(pool.clone());
    let (st, body) = call(&dev, "PUT", "/v1/admin/payment-methods", Some(token.as_str()), Some(json!({ "enabled": [] }))).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"]["code"], "payment_methods_empty", "{body}");

    let (st, listed) = call(&dev, "GET", "/v1/admin/payment-methods", Some(token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{listed}");
    assert!(
        listed.as_array().expect("list").iter().any(|m| m["enabled"] == true),
        "previous list kept: {listed}"
    );
}
