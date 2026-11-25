// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Toss Payments set up or not: customers are offered what Toss serves, and nothing without it.

mod common;

use api::auth::Role;
use axum::http::StatusCode;
use common::{
    Customer, TossEnv, call, customer, prod_app_gateways, seed_catalog, set_toss, staff_token,
    toss::{self, BILLING_SK, Shared, WINDOW_CK},
};
use serde_json::{Value, json};
use sqlx::PgPool;

/// A production app with the Toss card when given.
async fn env(pool: &PgPool, phone: &str, toss_card: Option<serde_json::Map<String, Value>>) -> (TossEnv, Shared, Customer) {
    seed_catalog(pool).await;
    let (toss_base, fake) = toss::start().await;
    let c = customer(&common::app(pool.clone()), pool, phone).await;
    let env = prod_app_gateways(pool.clone(), &toss_base).await;
    if let Some(card) = toss_card {
        set_toss(&env, card).await;
    }
    (env, fake, c)
}

async fn checkout(env: &TossEnv, c: &Customer, method: &str) -> (StatusCode, Value) {
    let visit = api::util::today_kst() + chrono::Duration::days(5);
    let body = json!({ "kind": "booking", "method": method,
        "booking": { "service_code": "studio", "address_id": c.address, "visit_date": visit, "start_hour": 9, "visit_notes": {} } });
    call(&env.app, "POST", "/v1/checkouts", Some(c.token.as_str()), Some(body)).await
}

/// What a current app sends: it opens Toss pages.
const TOSS: &str = "?gateways=tosspayments";

/// `(code, flow, gateway)` of the public methods list, as a current app reads it.
async fn methods(env: &TossEnv) -> Vec<(String, String, String)> {
    methods_for(env, TOSS).await
}

/// The methods list for an app sending `query` ("" is an app from before Toss, which opens PortOne pages only).
async fn methods_for(env: &TossEnv, query: &str) -> Vec<(String, String, String)> {
    let (st, list) = call(&env.app, "GET", &format!("/v1/payments/methods{query}"), None, None).await;
    assert_eq!(st, StatusCode::OK, "{list}");
    let s = |v: &Value| v.as_str().expect("string").to_string();
    list.as_array()
        .expect("list")
        .iter()
        .map(|m| (s(&m["code"]), s(&m["flow"]), s(&m["gateway"])))
        .collect()
}

async fn setup(env: &TossEnv, c: &Customer) -> Value {
    setup_for(env, c, TOSS).await
}

async fn setup_for(env: &TossEnv, c: &Customer, query: &str) -> Value {
    let (st, out) = call(&env.app, "GET", &format!("/v1/me/payment-methods/setup{query}"), Some(c.token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{out}");
    out
}

async fn overview_gateways(env: &TossEnv) -> (Value, Value) {
    let (admin, _) = staff_token(&env.state.db, Role::StaffAdmin).await;
    let (st, o) = call(&env.app, "GET", "/v1/admin/setup", Some(admin.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{o}");
    (o["payment_gateways"].clone(), o["payment_gateway"].clone())
}

#[sqlx::test(migrations = "../../migrations")]
async fn without_toss_payment_stays_unavailable(pool: PgPool) {
    let (env, _, c) = env(&pool, "010-7700-0001", None).await;
    assert!(methods(&env).await.is_empty());
    let (st, out) = checkout(&env, &c, "card").await;
    assert_eq!((st, out["error"]["code"].as_str()), (StatusCode::BAD_REQUEST, Some("payment_method_disabled")));
    let rows: i64 = sqlx::query_scalar("SELECT count(*) FROM checkouts").fetch_one(&pool).await.expect("count");
    assert_eq!(rows, 0, "no row is written");
    assert_eq!(setup(&env, &c).await, json!({ "enabled": false }));
    let (_, features) = call(&env.app, "GET", "/v1/features", None, None).await;
    assert_eq!(features["card_billing"], false);
    assert_eq!(overview_gateways(&env).await, (json!([]), Value::Null));
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_serves_every_enabled_method(pool: PgPool) {
    let (env, _, c) = env(&pool, "010-7700-0002", Some(toss::card(true))).await;
    let list = methods(&env).await;
    assert_eq!(list.len(), 10, "every method is on until an admin changes the list");
    assert!(list.iter().all(|(_, _, g)| g == "tosspayments"));
    let flow = |l: &[(String, String, String)], code: &str| l.iter().find(|m| m.0 == code).map(|m| m.1.clone());
    assert_eq!(flow(&list, "card").as_deref(), Some("billing"), "the 자동결제 pair saves cards");
    assert_eq!(
        flow(&list, "kakaopay").as_deref(),
        Some("checkout"),
        "easy pay is paid once: Toss saves cards only"
    );

    let (st, intent) = checkout(&env, &c, "card").await;
    assert_eq!(st, StatusCode::OK, "{intent}");
    assert_eq!(
        (intent["gateway"].as_str(), intent["channel_key"].as_str()),
        (Some("tosspayments"), Some(WINDOW_CK))
    );
    assert_eq!(setup(&env, &c).await["gateway"], "tosspayments");
    assert_eq!(
        overview_gateways(&env).await,
        (json!([{ "code": "tosspayments", "mode": "test" }]), json!("tosspayments"))
    );
    let (admin, _) = staff_token(&pool, Role::StaffAdmin).await;
    let (_, admin_list) = call(&env.app, "GET", "/v1/admin/payment-methods", Some(admin.as_str()), None).await;
    assert!(
        admin_list
            .as_array()
            .expect("list")
            .iter()
            .all(|m| m["gateway"] == "tosspayments" && m["configured"] == true),
        "{admin_list}"
    );

    let mut no_pair = toss::card(true);
    no_pair.remove("billing_client_key");
    no_pair.remove("billing_secret_key");
    set_toss(&env, no_pair).await;
    assert_eq!(flow(&methods(&env).await, "card").as_deref(), Some("checkout"), "no pair: card is one-off");
    assert_eq!(setup(&env, &c).await, json!({ "enabled": false }));
    let (_, features) = call(&env.app, "GET", "/v1/features", None, None).await;
    assert_eq!(features["card_billing"], false);
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_switched_off_stops_only_new_toss_payments_and_cards(pool: PgPool) {
    let (env, fake, c) = env(&pool, "010-7700-0004", Some(toss::card(true))).await;
    let tok = Some(c.token.as_str());
    let (_, open) = checkout(&env, &c, "card").await;
    assert_eq!(open["gateway"], "tosspayments");
    let issue = setup(&env, &c).await;
    assert_eq!(issue["gateway"], "tosspayments");
    let body = json!({ "provider": "card", "auth_key": "auth_1", "display_name": "토스 카드" });
    let (st, card) = call(&env.app, "POST", "/v1/me/payment-methods", tok, Some(body)).await;
    assert_eq!(st, StatusCode::OK, "{card}");

    set_toss(&env, toss::card(false)).await;
    assert!(methods(&env).await.is_empty(), "사용 off: nothing is offered");
    let (st, out) = checkout(&env, &c, "card").await;
    assert_eq!((st, out["error"]["code"].as_str()), (StatusCode::BAD_REQUEST, Some("payment_method_disabled")));
    assert_eq!(setup(&env, &c).await, json!({ "enabled": false }), "no new Toss cards");

    // The open Toss checkout still captures.
    let id = open["id"].as_str().expect("id");
    let confirm = json!({ "payment_key": "pk_off", "amount": open["amount"] });
    let (st, out) = call(&env.app, "POST", &format!("/v1/checkouts/{id}/toss-confirm"), None, Some(confirm)).await;
    assert_eq!(st, StatusCode::OK, "{out}");

    // The saved Toss card still charges on the 자동결제 MID.
    let paying = Customer {
        card: card["id"].as_str().expect("id").parse().expect("uuid"),
        token: c.token.clone(),
        ..c
    };
    common::book(&env.app, &paying, 6, None).await;
    let charges = fake.lock().expect("fake").calls_of("charge");
    assert_eq!(charges.iter().map(|c| c.secret.as_str()).collect::<Vec<_>>(), [BILLING_SK]);
}

#[sqlx::test(migrations = "../../migrations")]
async fn apps_from_before_toss_are_offered_nothing(pool: PgPool) {
    let (env, _, c) = env(&pool, "010-7700-0005", Some(toss::card(true))).await;
    assert!(methods_for(&env, "").await.is_empty(), "they can only open PortOne pages");
    assert_eq!(setup_for(&env, &c, "").await, json!({ "enabled": false }));
    assert!(methods_for(&env, "?gateways=portone").await.is_empty());
    assert_eq!(methods(&env).await.len(), 10, "a current app sees every method");
}

#[sqlx::test(migrations = "../../migrations")]
async fn no_card_is_saved_once_toss_stops_saving_cards(pool: PgPool) {
    let (env, _, c) = env(&pool, "010-7700-0007", Some(toss::card(true))).await;
    assert_eq!(setup(&env, &c).await["gateway"], "tosspayments", "the ticket is issued while Toss saves cards");
    set_toss(&env, toss::card(false)).await;
    let body = json!({ "provider": "card", "auth_key": "auth_1", "display_name": "카드" });
    let (st, out) = call(&env.app, "POST", "/v1/me/payment-methods", Some(c.token.as_str()), Some(body)).await;
    assert_eq!(
        (st, out["error"]["code"].as_str()),
        (StatusCode::SERVICE_UNAVAILABLE, Some("provider_not_configured")),
        "{out}"
    );
}
