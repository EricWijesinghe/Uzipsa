// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Password-only staff sign-in and the password step-up for sensitive actions, over the real router and a
//! migrated database. Needs DATABASE_URL (sqlx::test).

mod common;

use api::auth;
use axum::{Router, http::StatusCode};
use common::{call, call_owner};
use serde_json::{Value, json};
use sqlx::PgPool;
use uuid::Uuid;

const PASSWORD: &str = "staff-password-123";
/// A sensitive admin route behind the step-up (customer ledger export).
const EXPORT: &str = "/v1/admin/finance/export/ledger?period=month&anchor=2026-01-15";

async fn insert(db: &PgPool, email: &str, role: &str) -> Uuid {
    sqlx::query_scalar("INSERT INTO staff (email, name, password_hash, role) VALUES ($1, 'Test', $2, $3) RETURNING id")
        .bind(email)
        .bind(auth::hash_password(PASSWORD).expect("hash"))
        .bind(role)
        .fetch_one(db)
        .await
        .expect("insert staff")
}

async fn login(app: &Router, email: &str, password: &str) -> (StatusCode, Value) {
    call(app, "POST", "/v1/auth/staff/login", None, Some(json!({ "email": email, "password": password }))).await
}

async fn signed_in(app: &Router, email: &str) -> String {
    let (st, b) = login(app, email, PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    b["access_token"].as_str().expect("access token").to_string()
}

async fn step_up(app: &Router, token: &str, password: &str) -> (StatusCode, Value) {
    call_owner(app, "POST", "/v1/auth/staff/step-up", token, None, json!({ "password": password })).await
}

#[sqlx::test(migrations = "../../migrations")]
async fn password_alone_signs_in_even_for_rows_enrolled_before_the_change(db: PgPool) {
    let id = insert(&db, "old-admin@test.local", "admin").await;
    // Live databases still hold a second factor for every enrolled staff member.
    sqlx::query("UPDATE staff SET totp_enabled_at = now(), totp_secret = 'x', recovery_confirmed_at = now() WHERE id = $1")
        .bind(id)
        .execute(&db)
        .await
        .expect("old enrolment");
    let app = common::app(db.clone());
    let (st, b) = login(&app, "old-admin@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(b["access_token"].is_string() && b["refresh_token"].is_string(), "tokens at once: {b}");
    assert!(b.get("mfa_required").is_none() && b.get("mfa_token").is_none(), "{b}");

    let refresh = b["refresh_token"].as_str().unwrap();
    let (st, b) = call(&app, "POST", "/v1/auth/refresh", None, Some(json!({ "refresh_token": refresh }))).await;
    assert_eq!(st, StatusCode::OK, "refresh no longer depends on the old flag: {b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn new_staff_sign_in_without_any_enrolment(db: PgPool) {
    insert(&db, "new-consultant@test.local", "consultant").await;
    let app = common::app(db);
    let (st, b) = login(&app, "new-consultant@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(b["access_token"].is_string(), "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn old_second_factor_routes_are_gone(db: PgPool) {
    let id = insert(&db, "gone@test.local", "admin").await;
    let app = common::app(db);
    let token = signed_in(&app, "gone@test.local").await;
    for path in ["/v1/auth/staff/mfa/enrol", "/v1/auth/staff/mfa/enrol/confirm", "/v1/auth/staff/mfa/verify"] {
        let (st, _) = call(&app, "POST", path, None, Some(json!({ "mfa_token": "x", "code": "123456" }))).await;
        assert_eq!(st, StatusCode::NOT_FOUND, "{path}");
    }
    for path in [
        "/v1/auth/staff/mfa/step-up",
        "/v1/admin/me/recovery-codes",
        "/v1/admin/me/recovery-codes/confirm",
    ] {
        let (st, _) = call_owner(&app, "POST", path, &token, None, json!({ "code": "123456" })).await;
        assert_eq!(st, StatusCode::NOT_FOUND, "{path}");
    }
    let job = Uuid::now_v7();
    let (st, _) = call_owner(
        &app,
        "POST",
        &format!("/v1/admin/host/jobs/{job}/approve"),
        &token,
        None,
        json!({ "code": "123456" }),
    )
    .await;
    assert!(st == StatusCode::NOT_FOUND || st == StatusCode::METHOD_NOT_ALLOWED, "{st} for {id}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn sensitive_action_needs_a_step_up_by_password(db: PgPool) {
    insert(&db, "export@test.local", "admin").await;
    let app = common::app(db);
    let token = signed_in(&app, "export@test.local").await;
    let (st, b) = call_owner(&app, "GET", EXPORT, &token, None, Value::Null).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");

    let (st, b) = step_up(&app, &token, "wrong-password-123").await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::BAD_REQUEST, Some("wrong_password")), "{b}");

    let (st, b) = step_up(&app, &token, PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!(b["valid_minutes"], json!(5));
    let step = b["stepup_token"].as_str().expect("step-up token");
    let (st, _) = call_owner(&app, "GET", EXPORT, &token, Some(step), Value::Null).await;
    assert_eq!(st, StatusCode::OK);
    // The step-up token is not a session: it cannot stand in for the access token.
    let (st, _) = call(&app, "GET", "/v1/admin/me/account", Some(step), None).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED);
}

#[sqlx::test(migrations = "../../migrations")]
async fn wrong_step_up_passwords_count_toward_the_lock(db: PgPool) {
    let id = insert(&db, "guess@test.local", "admin").await;
    let app = common::app(db.clone());
    let token = signed_in(&app, "guess@test.local").await;
    for _ in 0..5 {
        let (st, b) = step_up(&app, &token, "wrong-password-123").await;
        assert_eq!(st, StatusCode::BAD_REQUEST, "{b}");
    }
    let locked: bool = sqlx::query_scalar("SELECT locked_until > now() FROM staff WHERE id = $1")
        .bind(id)
        .fetch_one(&db)
        .await
        .expect("row");
    assert!(locked, "five wrong step-ups lock the account like five wrong sign-ins");
    let (st, _) = step_up(&app, &token, PASSWORD).await;
    assert_eq!(st, StatusCode::TOO_MANY_REQUESTS, "the right password waits out the lock");
    let (st, _) = login(&app, "guess@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::TOO_MANY_REQUESTS, "sign-in shares the lock");
    let failures: i64 = sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'staff.stepup_failed' AND actor_id = $1")
        .bind(id)
        .fetch_one(&db)
        .await
        .expect("audit");
    assert_eq!(failures, 5);
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_step_up_belongs_to_one_caller_and_dies_with_the_sessions(db: PgPool) {
    insert(&db, "a@test.local", "admin").await;
    let b_id = insert(&db, "b@test.local", "admin").await;
    let app = common::app(db.clone());
    let a = signed_in(&app, "a@test.local").await;
    let b = signed_in(&app, "b@test.local").await;
    let (_, body) = step_up(&app, &a, PASSWORD).await;
    let a_step = body["stepup_token"].as_str().unwrap().to_string();
    let (st, body) = call_owner(&app, "GET", EXPORT, &b, Some(&a_step), Value::Null).await;
    assert_eq!(
        (st, body["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "A's step-up for B: {body}"
    );

    let (_, body) = step_up(&app, &b, PASSWORD).await;
    let b_step = body["stepup_token"].as_str().unwrap().to_string();
    sqlx::query("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1")
        .bind(b_id)
        .execute(&db)
        .await
        .expect("end sessions");
    let fresh = auth::issue_access_epoch(common::SECRET, b_id, auth::Role::StaffAdmin, 1).expect("new session");
    let (st, body) = call_owner(&app, "GET", EXPORT, &fresh, Some(&b_step), Value::Null).await;
    assert_eq!(
        (st, body["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "a step-up from before the sign-out: {body}"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn a_consultant_step_up_opens_no_admin_action(db: PgPool) {
    let id = insert(&db, "consult-step@test.local", "consultant").await;
    let app = common::app(db);
    let token = signed_in(&app, "consult-step@test.local").await;
    let (st, body) = step_up(&app, &token, PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{body}");
    let (st, _) = call_owner(&app, "GET", EXPORT, &token, body["stepup_token"].as_str(), Value::Null).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{id}");
}
