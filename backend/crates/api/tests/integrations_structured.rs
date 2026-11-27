// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Console integration sections over the real router: a Toss payout change needs the owner's step-up in the request,
//! while a manual payout save does not. Needs DATABASE_URL (sqlx::test).

mod common;

use api::{
    auth::Role,
    integrations::{self, Section},
};
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Request, StatusCode, header},
};
use common::{staff_token, test_config};
use serde_json::{Value, json};
use sqlx::PgPool;
use std::net::SocketAddr;
use tower::ServiceExt;
use uuid::Uuid;

/// One request with an optional `X-Step-Up` header, through the router.
async fn call_with_stepup(app: &Router, method: &str, uri: &str, token: &str, stepup: Option<&str>, body: Value) -> (StatusCode, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(uri)
        .header(header::AUTHORIZATION, format!("Bearer {token}"))
        .header(header::CONTENT_TYPE, "application/json");
    if let Some(step) = stepup {
        req = req.header("x-step-up", step);
    }
    let mut request = req.body(Body::from(body.to_string())).expect("valid request");
    request.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    let resp = app.clone().oneshot(request).await.expect("router is infallible");
    let status = resp.status();
    let bytes = axum::body::to_bytes(resp.into_body(), usize::MAX).await.expect("response body");
    (status, serde_json::from_slice(&bytes).unwrap_or(Value::Null))
}

/// The owner admin. Returns the access token and the staff id.
async fn enrolled_admin(db: &PgPool) -> (String, Uuid) {
    let (token, id) = staff_token(db, Role::StaffAdmin).await;
    common::make_owner(db, id).await;
    (token, id)
}

#[sqlx::test(migrations = "../../migrations")]
async fn toss_payout_change_needs_owner_step_up_and_manual_does_not(db: PgPool) {
    let app = common::app(db.clone());
    let (token, _) = enrolled_admin(&db).await;
    let toss = json!({ "mode": "toss", "secret_key": "test_sk_x", "security_key": "x" });

    let (st, _) = call_with_stepup(&app, "PUT", "/v1/admin/setup/payout", &token, None, toss.clone()).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "toss without a step-up must be refused");

    let (st, _) = call_with_stepup(&app, "PUT", "/v1/admin/setup/payout", &token, Some("000000"), toss.clone()).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "an old-style code must be refused");

    let manual = json!({ "mode": "manual" });
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/payout", &token, None, manual).await;
    assert_eq!(st, StatusCode::OK, "manual save needs no step-up: {body}");

    // The saved manual card is locked: an owner unlock lets the Toss change through the gate, then the values are checked.
    let (st, body) = call_with_stepup(
        &app,
        "POST",
        "/v1/admin/setup/payout/unlock",
        &token,
        Some(&common::stepup_of(&token)),
        Value::Null,
    )
    .await;
    assert_eq!(st, StatusCode::OK, "unlock: {body}");
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/payout", &token, None, toss).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "gate passed, values refused: {body}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn clearing_a_saved_toss_payout_needs_owner_step_up_and_manual_does_not(db: PgPool) {
    let app = common::app(db.clone());
    let (token, id) = enrolled_admin(&db).await;

    let manual = json!({ "mode": "manual" });
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/payout", &token, None, manual).await;
    assert_eq!(st, StatusCode::OK, "manual save: {body}");
    let (st, body) = call_with_stepup(
        &app,
        "POST",
        "/v1/admin/setup/payout/unlock",
        &token,
        Some(&common::stepup_of(&token)),
        Value::Null,
    )
    .await;
    assert_eq!(st, StatusCode::OK, "unlock: {body}");
    let (st, body) = call_with_stepup(&app, "DELETE", "/v1/admin/setup/payout", &token, None, Value::Null).await;
    assert_eq!(st, StatusCode::OK, "clearing an unlocked manual payout needs no step-up: {body}");

    // Seeded directly: the route itself refuses to write a Toss config without the owner's step-up.
    let toss = json!({ "mode": "toss", "secret_key": "test_sk_x", "security_key": "x" });
    sqlx::query("UPDATE integration_settings SET unlocked_until = now() + interval '1 minute', unlocked_by = $1 WHERE section = 'payout'")
        .bind(id)
        .execute(&db)
        .await
        .expect("open window");
    let saved = integrations::save_section(&db, &test_config().data_key, Section::Payout, toss.as_object().expect("object"), id)
        .await
        .expect("seed toss payout");
    assert!(saved, "seeding needs the owner's open window");
    let (st, body) = call_with_stepup(&app, "DELETE", "/v1/admin/setup/payout", &token, None, Value::Null).await;
    assert_eq!(
        (st, body["error"]["code"].as_str()),
        (StatusCode::CONFLICT, Some("card_locked")),
        "a locked Toss payout cannot be cleared: {body}"
    );
    let kept = integrations::load_section(&db, &test_config().data_key, Section::Payout).await.expect("load");
    assert_eq!(kept.get("mode"), Some(&json!("toss")), "a refused clear keeps the saved config");

    let (st, body) = call_with_stepup(
        &app,
        "POST",
        "/v1/admin/setup/payout/unlock",
        &token,
        Some(&common::stepup_of(&token)),
        Value::Null,
    )
    .await;
    assert_eq!(st, StatusCode::OK, "unlock: {body}");
    let (st, body) = call_with_stepup(&app, "DELETE", "/v1/admin/setup/payout", &token, None, Value::Null).await;
    assert_eq!(st, StatusCode::OK, "an unlocked Toss payout clears: {body}");
    let gone = integrations::load_section(&db, &test_config().data_key, Section::Payout).await.expect("load");
    assert!(gone.is_empty(), "the Toss config is removed");
}

#[sqlx::test(migrations = "../../migrations")]
async fn push_with_malformed_service_account_json_is_a_400(db: PgPool) {
    let app = common::app(db.clone());
    let (token, _) = staff_token(&db, Role::StaffAdmin).await;
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/push", &token, None, json!({ "service_account": "{not json" })).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"]["code"], "invalid_service_account");
}

#[sqlx::test(migrations = "../../migrations")]
async fn apple_with_a_bad_private_key_pem_is_a_400(db: PgPool) {
    let app = common::app(db.clone());
    let (token, _) = staff_token(&db, Role::StaffAdmin).await;
    let bad = json!({
        "client_ids": "com.x",
        "team_id": "TEAM123456",
        "key_id": "KEY1234567",
        "private_key": "-----BEGIN PRIVATE KEY-----\nnot a key\n-----END PRIVATE KEY-----"
    });
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/apple", &token, None, bad).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"]["code"], "invalid_private_key");
}

#[sqlx::test(migrations = "../../migrations")]
async fn saved_console_value_beats_the_env_key_after_load(db: PgPool) {
    let (_, id) = staff_token(&db, Role::StaffAdmin).await;
    let mut config = test_config();
    config.kakao_app_id = Some("env-app".to_string());
    let saved = json!({ "app_id": "console-app" });
    integrations::save_section(&db, &config.data_key, Section::Kakao, saved.as_object().expect("object"), id)
        .await
        .expect("save kakao");
    let integ = integrations::load(&db, &config).await.expect("load integrations");
    assert_eq!(integ.kakao_app_id.as_deref(), Some("console-app"));
}

#[sqlx::test(migrations = "../../migrations")]
async fn backup_test_against_an_unreachable_endpoint_reports_unreachable(db: PgPool) {
    let app = common::app(db.clone());
    let (token, owner) = staff_token(&db, Role::StaffAdmin).await;
    common::make_owner(&db, owner).await;
    let cfg = json!({
        "endpoint": "https://backup.invalid",
        "region": "ap-northeast-2",
        "bucket": "malkkeum-backup",
        "access_key": "AKIAEXAMPLE",
        "secret_key": "examplesecret"
    });
    let (st, body) = call_with_stepup(&app, "PUT", "/v1/admin/setup/backup", &token, None, cfg).await;
    assert_eq!(st, StatusCode::OK, "{body}");
    // A saved card is locked, but the test only reads the saved values, so the owner runs it without an unlock.
    let (st, body) = call_with_stepup(&app, "POST", "/v1/admin/setup/backup/test", &token, None, Value::Null).await;
    assert_eq!(st, StatusCode::OK, "{body}");
    assert_eq!(body["code"], "unreachable");

    let (admin, _) = staff_token(&db, Role::StaffAdmin).await;
    let (st, body) = call_with_stepup(&app, "POST", "/v1/admin/setup/backup/test", &admin, None, Value::Null).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "only the owner tests a locked card: {body}");
}
