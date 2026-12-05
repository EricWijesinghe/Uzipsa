// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Owner account over the real router and a migrated database: the owner gate (live flag, then a password
//! step-up), claim and transfer, alert number, password, sign-out-everywhere, and the server-issued password
//! reset. Needs DATABASE_URL (sqlx::test).

mod common;

use api::{auth, owner};
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Request, StatusCode, header},
};
use common::call;
use serde_json::{Value, json};
use sqlx::PgPool;
use std::net::SocketAddr;
use tower::ServiceExt;
use uuid::Uuid;

const PASSWORD: &str = "owner-password-123";
const NEW_PASSWORD: &str = "owner-password-456-new";

/// A signed-in staff member: id, access token, refresh token.
struct Staff {
    id: Uuid,
    token: String,
    refresh: String,
}

async fn insert_staff(db: &PgPool, email: &str, role: &str, is_owner: bool) -> Uuid {
    let hash = auth::hash_password(PASSWORD).expect("hash");
    sqlx::query_scalar("INSERT INTO staff (email, name, password_hash, role, is_owner) VALUES ($1, 'Test', $2, $3, $4) RETURNING id")
        .bind(email)
        .bind(hash)
        .bind(role)
        .bind(is_owner)
        .fetch_one(db)
        .await
        .expect("insert staff")
}

async fn password_step(app: &Router, email: &str, password: &str) -> (StatusCode, Value) {
    call(app, "POST", "/v1/auth/staff/login", None, Some(json!({ "email": email, "password": password }))).await
}

/// Gives an owner a sign-in phone; owner-power changes are refused without an SMS route (`owner_phone_required`).
async fn with_phone(db: &PgPool, id: Uuid) {
    let digits = id.as_u128() % 100_000_000;
    sqlx::query("UPDATE staff SET phone = $2 WHERE id = $1")
        .bind(id)
        .bind(format!("010{digits:08}"))
        .execute(db)
        .await
        .expect("owner phone");
}

/// An admin signed in with the password alone. Returns the signed-in staff member.
async fn enrolled(db: &PgPool, app: &Router, email: &str, is_owner: bool) -> Staff {
    let id = insert_staff(db, email, "admin", is_owner).await;
    let (st, b) = password_step(app, email, PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    Staff {
        id,
        token: b["access_token"].as_str().unwrap().to_string(),
        refresh: b["refresh_token"].as_str().unwrap().to_string(),
    }
}

/// Enters the password again (`POST /auth/staff/step-up`) and returns the step-up token.
async fn fresh(app: &Router, staff: &Staff) -> String {
    let (st, b) = owner_call(app, "POST", "/v1/auth/staff/step-up", &staff.token, None, Some(json!({ "password": PASSWORD }))).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    b["stepup_token"].as_str().unwrap().to_string()
}

/// One request with the step-up token in `X-Step-Up` (or none when `stepup` is None).
async fn owner_call(app: &Router, method: &str, uri: &str, token: &str, stepup: Option<&str>, body: Option<Value>) -> (StatusCode, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(uri)
        .header(header::AUTHORIZATION, format!("Bearer {token}"));
    if let Some(step) = stepup {
        req = req.header("x-step-up", step);
    }
    let payload = match body {
        Some(v) => {
            req = req.header(header::CONTENT_TYPE, "application/json");
            Body::from(v.to_string())
        }
        None => Body::empty(),
    };
    let mut request = req.body(payload).expect("request");
    request.extensions_mut().insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40_000))));
    let resp = app.clone().oneshot(request).await.expect("router is infallible");
    let status = resp.status();
    let bytes = axum::body::to_bytes(resp.into_body(), usize::MAX).await.expect("body");
    (status, serde_json::from_slice(&bytes).unwrap_or(Value::Null))
}

async fn is_owner(db: &PgPool, id: Uuid) -> bool {
    sqlx::query_scalar("SELECT is_owner FROM staff WHERE id = $1")
        .bind(id)
        .fetch_one(db)
        .await
        .expect("row")
}

const PHONE_CALL: (&str, &str) = ("PUT", "/v1/admin/me/alert-phone");

#[sqlx::test(migrations = "../../migrations")]
async fn non_owner_admin_is_refused_on_owner_routes(db: PgPool) {
    let app = common::app(db.clone());
    let staff = enrolled(&db, &app, "plain@test.local", false).await;
    let code = fresh(&app, &staff).await;
    let (st, b) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &staff.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!(st, StatusCode::FORBIDDEN, "a step-up does not make a non-owner the owner: {b}");
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &staff.token, None, Some(json!({ "phone": "010-1234-5678" }))).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "a non-owner is refused before any password prompt: {b}");
    assert_eq!(b["error"]["code"], json!("forbidden"), "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn consultant_cannot_read_owner_account(db: PgPool) {
    let id = insert_staff(&db, "consult@test.local", "consultant", false).await;
    let token = auth::issue_access(common::SECRET, id, auth::Role::StaffConsultant).expect("token");
    let (st, _) = call(&common::app(db), "GET", "/v1/admin/me/account", Some(token.as_str()), None).await;
    assert_eq!(st, StatusCode::FORBIDDEN);
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_request_needs_a_fresh_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "owner1@test.local", true).await;
    let body = Some(json!({ "phone": "010-1234-5678" }));
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, None, body.clone()).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "missing step-up: {b}"
    );
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, Some("000000"), body.clone()).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "an old-style code is not a step-up: {b}"
    );
    // The access token in the step-up header is refused: its audience is the API, not step-up.
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, Some(owner.token.as_str()), body.clone()).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, Some(code.as_str()), body.clone()).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    // The token is spent by the first owner action: a second one needs a fresh password entry.
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, Some(code.as_str()), body.clone()).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "single use: {b}"
    );
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, PHONE_CALL.0, PHONE_CALL.1, &owner.token, Some(code.as_str()), body).await;
    assert_eq!(st, StatusCode::OK, "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_step_up_is_burned_even_when_the_action_is_refused(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "owner-burn@test.local", true).await;
    let code = fresh(&app, &owner).await;
    // A bad phone number is refused by the handler, but the token is already spent.
    let (st, _) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "12" })),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);
    let (st, b) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn non_owner_sensitive_routes_keep_a_reusable_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let admin = enrolled(&db, &app, "reuse-admin@test.local", false).await;
    let code = fresh(&app, &admin).await;
    for _ in 0..2 {
        let (st, b) = owner_call(&app, "GET", EXPORT, &admin.token, Some(code.as_str()), None).await;
        assert_ne!(b["error"]["code"].as_str(), Some("stepup_required"), "the export is not owner-only: {b} {st}");
    }
}

#[sqlx::test(migrations = "../../migrations")]
async fn demoted_owner_is_refused_on_the_live_flag(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "owner4@test.local", true).await;
    sqlx::query("UPDATE staff SET is_owner = FALSE WHERE id = $1")
        .bind(owner.id)
        .execute(&db)
        .await
        .expect("demote");
    let code = fresh(&app, &owner).await;
    let (st, _) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!(st, StatusCode::FORBIDDEN, "token still says admin, the row says no");
}

#[sqlx::test(migrations = "../../migrations")]
async fn sign_out_everywhere_kills_tokens_refresh_and_the_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "owner5@test.local", true).await;
    let code = fresh(&app, &owner).await;
    let (st, _) = owner_call(&app, "POST", "/v1/admin/me/sign-out-all", &owner.token, Some(code.as_str()), None).await;
    assert_eq!(st, StatusCode::OK);
    let (st, _) = call(&app, "GET", "/v1/admin/me/account", Some(owner.token.as_str()), None).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "access token from before the epoch bump");
    let (st, _) = call(&app, "POST", "/v1/auth/refresh", None, Some(json!({ "refresh_token": owner.refresh }))).await;
    assert_ne!(st, StatusCode::OK, "refresh token is revoked");
    // A new session cannot reuse the step-up token from before the sign-out.
    let (_, b) = password_step(&app, "owner5@test.local", PASSWORD).await;
    let token = b["access_token"].as_str().unwrap();
    let (st, b) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");
}

const EXPORT: &str = "/v1/admin/finance/export/ledger?period=month&anchor=2026-01-15";

#[sqlx::test(migrations = "../../migrations")]
async fn signing_out_one_device_ends_its_step_up_tokens(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "owner-logout@test.local", true).await;
    let code = fresh(&app, &owner).await;
    let (_, b) = owner_call(&app, "GET", EXPORT, &owner.token, Some(code.as_str()), None).await;
    assert_ne!(b["error"]["code"].as_str(), Some("stepup_required"), "the reusable step-up works before: {b}");
    let (st, _) = call(&app, "POST", "/v1/auth/logout", None, Some(json!({ "refresh_token": owner.refresh }))).await;
    assert_eq!(st, StatusCode::OK);
    let (st, _) = call(&app, "GET", "/v1/admin/me/account", Some(owner.token.as_str()), None).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "the signed-out device's access token ends");
    let (_, b) = password_step(&app, "owner-logout@test.local", PASSWORD).await;
    let token = b["access_token"].as_str().unwrap();
    let (st, b) = owner_call(&app, "GET", EXPORT, token, Some(code.as_str()), None).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "the reusable step-up ends: {b}"
    );
    let (st, b) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "so does the owner gate: {b}"
    );
}

#[sqlx::test(migrations = "../../migrations")]
async fn signing_out_another_device_ends_its_step_up_and_keeps_the_others_signed_in(db: PgPool) {
    let app = common::app(db.clone());
    let mobile = enrolled(&db, &app, "two-devices@test.local", false).await;
    let code = fresh(&app, &mobile).await;
    let (_, desk) = password_step(&app, "two-devices@test.local", PASSWORD).await;
    let desk_token = desk["access_token"].as_str().unwrap();
    let (st, list) = owner_call(&app, "GET", "/v1/auth/sessions", desk_token, None, None).await;
    assert_eq!(st, StatusCode::OK, "{list}");
    // Most recently refreshed first: the phone signed in before the desk.
    let phone_session = list["sessions"][1]["session_id"].as_str().unwrap().to_string();
    let (st, _) = owner_call(&app, "DELETE", &format!("/v1/auth/sessions/{phone_session}"), desk_token, None, None).await;
    assert_eq!(st, StatusCode::OK);
    let (st, renewed) = call(&app, "POST", "/v1/auth/refresh", None, Some(json!({ "refresh_token": desk["refresh_token"] }))).await;
    assert_eq!(st, StatusCode::OK, "the desk stays signed in: {renewed}");
    let (st, b) = owner_call(&app, "GET", EXPORT, renewed["access_token"].as_str().unwrap(), Some(code.as_str()), None).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "the phone's step-up ends: {b}"
    );
    let (st, _) = call(&app, "POST", "/v1/auth/refresh", None, Some(json!({ "refresh_token": mobile.refresh }))).await;
    assert_ne!(st, StatusCode::OK, "the phone is signed out");
}

#[sqlx::test(migrations = "../../migrations")]
async fn claim_is_allowed_only_while_no_owner_exists(db: PgPool) {
    let app = common::app(db.clone());
    let first = enrolled(&db, &app, "claim1@test.local", false).await;
    let second = enrolled(&db, &app, "claim2@test.local", false).await;

    let code = fresh(&app, &first).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/owner/claim", &first.token, Some(code.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(is_owner(&db, first.id).await);

    let code = fresh(&app, &second).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/owner/claim", &second.token, Some(code.as_str()), None).await;
    assert_eq!(st, StatusCode::CONFLICT, "{b}");
    assert!(!is_owner(&db, second.id).await);
}

#[sqlx::test(migrations = "../../migrations")]
async fn claim_needs_the_claimants_own_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let claimant = enrolled(&db, &app, "noclaim@test.local", false).await;
    let other = enrolled(&db, &app, "other-claim@test.local", false).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/owner/claim", &claimant.token, None, None).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");
    let others = fresh(&app, &other).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/owner/claim", &claimant.token, Some(others.as_str()), None).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "another admin's step-up does not count: {b}"
    );
    assert!(!is_owner(&db, claimant.id).await);
}

#[sqlx::test(migrations = "../../migrations")]
async fn transfer_needs_the_owner_step_up_and_an_active_admin(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "from@test.local", true).await;
    with_phone(&db, owner.id).await;
    let target = enrolled(&db, &app, "to@test.local", false).await;
    let consultant = insert_staff(&db, "consultant-target@test.local", "consultant", false).await;
    let code = fresh(&app, &owner).await;
    let transfer = |to: Uuid, step: Option<&str>| {
        let (app, token, step) = (app.clone(), owner.token.clone(), step.map(str::to_string));
        async move { owner_call(&app, "POST", "/v1/admin/owner/transfer", &token, step.as_deref(), Some(json!({ "to": to }))).await }
    };

    let (st, _) = transfer(owner.id, Some(&code)).await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "cannot transfer to self");
    let (st, b) = transfer(target.id, None).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::FORBIDDEN, Some("stepup_required")), "{b}");
    let (st, b) = transfer(consultant, Some(&code)).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::BAD_REQUEST, Some("owner_target_invalid")),
        "{b}"
    );
    assert!(is_owner(&db, owner.id).await, "nothing changed");

    // An old console still sends the new owner's code: it is ignored. The refused target spent the last step-up.
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(
        &app,
        "POST",
        "/v1/admin/owner/transfer",
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "to": target.id, "code": "000000" })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(!is_owner(&db, owner.id).await);
    assert!(is_owner(&db, target.id).await);

    let (st, _) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!(st, StatusCode::FORBIDDEN, "the old owner is out");
}

#[sqlx::test(migrations = "../../migrations")]
async fn alert_phone_is_validated_masked_and_told_to_the_old_number(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "phone@test.local", true).await;
    let code = fresh(&app, &owner).await;
    let (st, _) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "123" })),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);

    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-1234-5678" })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert_eq!(b["alert_phone_masked"], json!("010-****-5678"));

    // Second change: the number being replaced gets the SMS (dev mode only logs it, so this passes).
    let code = fresh(&app, &owner).await;
    let (st, _) = owner_call(
        &app,
        PHONE_CALL.0,
        PHONE_CALL.1,
        &owner.token,
        Some(code.as_str()),
        Some(json!({ "phone": "010-9999-0000" })),
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    let (st, account) = call(&app, "GET", "/v1/admin/me/account", Some(owner.token.as_str()), None).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(account["alert_phone_masked"], json!("010-****-0000"));
    assert_eq!(account["is_owner"], json!(true));
    assert_eq!(account["rank"], json!("developer"));
    assert!(account.get("two_factor_enrolled").is_none(), "{account}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn password_change_needs_the_current_password_and_ends_sessions(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "pw@test.local", true).await;
    let plain = enrolled(&db, &app, "pw-plain@test.local", false).await;
    let body = |current: &str| Some(json!({ "current_password": current, "new_password": NEW_PASSWORD }));
    let (st, _) = owner_call(&app, "POST", "/v1/admin/me/password", &plain.token, None, body(PASSWORD)).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "owner only");
    let (st, b) = owner_call(&app, "POST", "/v1/admin/me/password", &owner.token, None, body("not-the-one-123")).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::BAD_REQUEST, Some("wrong_password")), "{b}");

    // The current password is the re-entry: no step-up token is needed.
    let (st, b) = owner_call(&app, "POST", "/v1/admin/me/password", &owner.token, None, body(PASSWORD)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (st, _) = call(&app, "GET", "/v1/admin/me/account", Some(owner.token.as_str()), None).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "the session that changed the password ends too");
    let (st, _) = password_step(&app, "pw@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "old password is dead");
    let (st, b) = password_step(&app, "pw@test.local", NEW_PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(b["access_token"].is_string(), "the new password signs in straight away: {b}");
}

fn reset(email: &str, code: &str, new_password: &str) -> Option<Value> {
    Some(json!({ "email": email, "code": code, "new_password": new_password }))
}

#[sqlx::test(migrations = "../../migrations")]
async fn reset_code_sets_a_new_password_once_and_ends_sessions(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "lost@test.local", true).await;
    with_phone(&db, owner.id).await;
    let code = owner::issue_reset_code(&db, owner.id).await.expect("reset code");
    let ttl: f64 = sqlx::query_scalar("SELECT extract(epoch FROM expires_at - created_at)::float8 FROM owner_reset_codes WHERE staff_id = $1")
        .bind(owner.id)
        .fetch_one(&db)
        .await
        .expect("ttl");
    assert!((ttl - 3600.0).abs() < 5.0, "one hour, got {ttl}");
    sqlx::query("UPDATE staff SET locked_until = now() + interval '15 minutes', failed_logins = 3 WHERE id = $1")
        .bind(owner.id)
        .execute(&db)
        .await
        .expect("lock");

    let (st, b) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, reset("lost@test.local", &code, "short")).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::BAD_REQUEST, Some("weak_password")), "{b}");
    let (st, b) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, reset("lost@test.local", &code, NEW_PASSWORD)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(is_owner(&db, owner.id).await, "owner keeps the role");
    let (st, _) = call(&app, "GET", "/v1/admin/me/account", Some(owner.token.as_str()), None).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "every session ends");
    let (st, _) = call(&app, "POST", "/v1/auth/refresh", None, Some(json!({ "refresh_token": owner.refresh }))).await;
    assert_ne!(st, StatusCode::OK, "refresh token is revoked");

    let (st, _) = call(
        &app,
        "POST",
        "/v1/auth/staff/owner-reset",
        None,
        reset("lost@test.local", &code, "another-password-789"),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "the code is single use");

    // The lock is cleared and the new password signs in with no second step.
    let (st, _) = password_step(&app, "lost@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "the old password is dead");
    let (st, b) = password_step(&app, "lost@test.local", NEW_PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(b["access_token"].is_string(), "{b}");
    let n: i64 = sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'owner.password_reset' AND actor_id = $1")
        .bind(owner.id)
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(n, 1, "audited");
}

#[sqlx::test(migrations = "../../migrations")]
async fn reset_code_clears_the_sign_in_lockout(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "locked@test.local", true).await;
    with_phone(&db, owner.id).await;
    let (st, _) = password_step(&app, "locked@test.local", "wrong-password-000").await;
    assert_eq!(st, StatusCode::UNAUTHORIZED);
    // Lock the keys that failure wrote (the server's own view of this client's address) for an hour.
    sqlx::query("UPDATE auth_lockouts SET fails = 20, locked_until = now() + interval '1 hour', expires_at = now() + interval '2 hours'")
        .execute(&db)
        .await
        .unwrap();
    sqlx::query(
        "INSERT INTO auth_lockouts (key, fails, locked_until, expires_at) VALUES ('staff:other@test.local', 20, now() + interval '1 hour', now() + interval '2 hours')",
    )
    .execute(&db)
    .await
    .unwrap();
    let locked: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM auth_lockouts WHERE key = 'staff:locked@test.local' OR (key LIKE 'staff-ip:%' AND key LIKE '%|locked@test.local')",
    )
    .fetch_one(&db)
    .await
    .unwrap();
    assert_eq!(locked, 2, "the failure wrote the pair and the account key");
    let (st, _) = password_step(&app, "locked@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::TOO_MANY_REQUESTS, "locked out before the reset");
    let code = owner::issue_reset_code(&db, owner.id).await.expect("reset code");
    let (st, b) = call(
        &app,
        "POST",
        "/v1/auth/staff/owner-reset",
        None,
        reset("locked@test.local", &code, NEW_PASSWORD),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let (st, b) = password_step(&app, "locked@test.local", NEW_PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "the new password signs in at once: {b}");
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM auth_lockouts WHERE key LIKE 'staff%'")
        .fetch_one(&db)
        .await
        .unwrap();
    assert_eq!(left, 1, "only another account's lockout is left");
}

#[sqlx::test(migrations = "../../migrations")]
async fn wrong_expired_or_foreign_reset_codes_all_fail_the_same_way(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "late@test.local", true).await;
    with_phone(&db, owner.id).await;
    let plain = enrolled(&db, &app, "notowner@test.local", false).await;
    let code = owner::issue_reset_code(&db, owner.id).await.expect("reset code");
    sqlx::query("UPDATE owner_reset_codes SET expires_at = now() - interval '1 second' WHERE staff_id = $1")
        .bind(owner.id)
        .execute(&db)
        .await
        .unwrap();
    let plain_code = owner::issue_reset_code(&db, plain.id).await.expect("reset code");
    let cases = [
        ("late@test.local", code.as_str(), "expired"),
        ("late@test.local", "AAAA-AAAA-AAAA-AAAA", "wrong code"),
        ("nobody@test.local", "AAAA-AAAA-AAAA-AAAA", "unknown email"),
        ("notowner@test.local", plain_code.as_str(), "not the owner"),
    ];
    for (email, c, why) in cases {
        let (st, b) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, reset(email, c, NEW_PASSWORD)).await;
        assert_eq!(
            (st, b["error"]["code"].as_str()),
            (StatusCode::BAD_REQUEST, Some("reset_code_invalid")),
            "{why}: {b}"
        );
    }
    let (st, _) = password_step(&app, "late@test.local", PASSWORD).await;
    assert_eq!(st, StatusCode::OK, "a failed attempt changes nothing");
}

#[sqlx::test(migrations = "../../migrations")]
async fn repeated_wrong_reset_codes_lock_out(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "guess@test.local", true).await;
    with_phone(&db, owner.id).await;
    let code = owner::issue_reset_code(&db, owner.id).await.expect("reset code");
    let mut last = StatusCode::OK;
    for _ in 0..12 {
        last = call(
            &app,
            "POST",
            "/v1/auth/staff/owner-reset",
            None,
            reset("guess@test.local", "AAAA-AAAA-AAAA-AAAA", NEW_PASSWORD),
        )
        .await
        .0;
        if last == StatusCode::TOO_MANY_REQUESTS {
            break;
        }
    }
    assert_eq!(last, StatusCode::TOO_MANY_REQUESTS, "guessing is counted");
    let (st, _) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, reset("guess@test.local", &code, NEW_PASSWORD)).await;
    assert_eq!(st, StatusCode::TOO_MANY_REQUESTS, "even the right code waits out the lockout");
}

#[sqlx::test(migrations = "../../migrations")]
async fn setup_marks_the_first_admin_as_owner(db: PgPool) {
    api::routes::setup::ensure_setup_code(&db, Some("OWNERSET2026"), None)
        .await
        .expect("setup code");
    let app = common::app(db.clone());
    let (st, b) = call(
        &app,
        "POST",
        "/v1/setup/admin",
        None,
        Some(json!({ "code": "OWNERSET2026", "email": "first@test.local", "name": "First", "password": "Dahae-first-owner-2026" })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let flag: bool = sqlx::query_scalar("SELECT is_owner FROM staff WHERE email = 'first@test.local'")
        .fetch_one(&db)
        .await
        .unwrap();
    assert!(flag);
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_cannot_be_deactivated_by_another_admin(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "keep-owner@test.local", true).await;
    let other = enrolled(&db, &app, "other-admin@test.local", false).await;
    let (st, b) = call(
        &app,
        "POST",
        &format!("/v1/admin/staff/{}/active", owner.id),
        Some(other.token.as_str()),
        Some(json!({ "active": false })),
    )
    .await;
    assert_eq!(st, StatusCode::BAD_REQUEST, "{b}");
    assert_eq!(b["error"]["code"], json!("owner_cannot_deactivate"));
    let active: bool = sqlx::query_scalar("SELECT active FROM staff WHERE id = $1")
        .bind(owner.id)
        .fetch_one(&db)
        .await
        .expect("row");
    assert!(active, "the owner stays active");
    assert!(is_owner(&db, owner.id).await);
}

#[sqlx::test(migrations = "../../migrations")]
async fn making_an_admin_needs_the_owner_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "make-owner@test.local", true).await;
    with_phone(&db, owner.id).await;
    let plain = enrolled(&db, &app, "make-plain@test.local", false).await;
    let new_admin = json!({ "email": "new-admin@test.local", "name": "New Admin", "role": "admin", "password": "Dahae-new-admin-2026" });
    let (st, b) = call(&app, "POST", "/v1/admin/staff", Some(plain.token.as_str()), Some(new_admin.clone())).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{b}");
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff", &owner.token, None, Some(new_admin.clone())).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "no step-up: {b}"
    );
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff", &owner.token, Some(code.as_str()), Some(new_admin)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let consultant = json!({ "email": "consult-new@test.local", "name": "Consult", "role": "consultant", "password": "Dahae-consult-2026" });
    let (st, b) = call(&app, "POST", "/v1/admin/staff", Some(plain.token.as_str()), Some(consultant)).await;
    assert_eq!(st, StatusCode::OK, "consultants need no owner step-up: {b}");
}

/// A set account's code goes by SMS to its own number on file (copy would hand the caller the password).
fn reset_body() -> Value {
    json!({ "channel": "sms" })
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_password_reset_is_refused_to_others_and_needs_the_owner_step_up(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "reset-owner@test.local", true).await;
    let other = enrolled(&db, &app, "reset-other@test.local", false).await;
    sqlx::query("UPDATE staff SET phone = '01099990000' WHERE id = $1")
        .bind(owner.id)
        .execute(&db)
        .await
        .expect("phone on file");
    let uri = format!("/v1/admin/staff/{}/password-reset", owner.id);
    let (st, b) = call(&app, "POST", &uri, Some(other.token.as_str()), Some(reset_body())).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{b}");
    let (st, b) = owner_call(&app, "POST", &uri, &owner.token, None, Some(reset_body())).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "no step-up: {b}"
    );
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", &uri, &owner.token, Some(code.as_str()), Some(reset_body())).await;
    assert_eq!(st, StatusCode::OK, "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn claim_releases_an_inactive_owner_slot(db: PgPool) {
    let app = common::app(db.clone());
    let old = enrolled(&db, &app, "old-owner@test.local", true).await;
    let heir = enrolled(&db, &app, "heir@test.local", false).await;
    sqlx::query("UPDATE staff SET active = FALSE WHERE id = $1")
        .bind(old.id)
        .execute(&db)
        .await
        .expect("deactivate");
    let code = fresh(&app, &heir).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/owner/claim", &heir.token, Some(code.as_str()), None).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    assert!(is_owner(&db, heir.id).await);
    assert!(!is_owner(&db, old.id).await, "the inactive row no longer holds the flag");
}

#[sqlx::test(migrations = "../../migrations")]
async fn live_check_refuses_a_staff_token_from_before_sign_out(db: PgPool) {
    // The websocket upgrade and the extractors share this check: a socket must not outlive a sign-out.
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "ws-owner@test.local", true).await;
    let keys = [common::SECRET];
    assert!(auth::verify_access_live(&db, &keys, &owner.token).await.is_ok(), "a live session passes");
    let code = fresh(&app, &owner).await;
    let (st, _) = owner_call(&app, "POST", "/v1/admin/me/sign-out-all", &owner.token, Some(code.as_str()), None).await;
    assert_eq!(st, StatusCode::OK);
    assert!(auth::verify_access_live(&db, &keys, &owner.token).await.is_err(), "the old token is refused");
}

#[sqlx::test(migrations = "../../migrations")]
async fn admin_invite_needs_the_owner_step_up_and_a_consultant_invite_does_not(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "invite-owner@test.local", true).await;
    let plain = enrolled(&db, &app, "invite-plain@test.local", false).await;
    let admin_invite = json!({ "email": "invite-admin@test.local", "name": "Admin", "phone": "01055556666", "role": "admin", "channel": "copy" });
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff/invite", &owner.token, None, Some(admin_invite.clone())).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "admin invite without step-up: {b}"
    );
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff/invite", &owner.token, Some(code.as_str()), Some(admin_invite)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
    let consultant = json!({ "email": "invite-consult@test.local", "name": "Consult", "phone": "01077778888", "role": "consultant", "channel": "copy" });
    let (st, b) = call(&app, "POST", "/v1/admin/staff/invite", Some(plain.token.as_str()), Some(consultant)).await;
    assert_eq!(st, StatusCode::OK, "consultant invite needs no step-up: {b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn reactivating_an_admin_needs_the_owner_step_up(db: PgPool) {
    // AUTHZ-5: an admin the owner removed is not switched back on by another admin.
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "revive-owner@test.local", true).await;
    with_phone(&db, owner.id).await;
    let plain = enrolled(&db, &app, "revive-plain@test.local", false).await;
    let removed = insert_staff(&db, "revive-removed@test.local", "admin", false).await;
    let consultant = insert_staff(&db, "revive-consultant@test.local", "consultant", false).await;
    for id in [removed, consultant] {
        sqlx::query("UPDATE staff SET active = FALSE WHERE id = $1")
            .bind(id)
            .execute(&db)
            .await
            .expect("deactivate");
    }
    let on = Some(json!({ "active": true }));
    let uri = format!("/v1/admin/staff/{removed}/active");

    let (st, b) = call(&app, "POST", &uri, Some(plain.token.as_str()), on.clone()).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "{b}");
    let (st, b) = owner_call(&app, "POST", &uri, &owner.token, None, on.clone()).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::FORBIDDEN, Some("stepup_required")),
        "no step-up: {b}"
    );
    let active: bool = sqlx::query_scalar("SELECT active FROM staff WHERE id = $1")
        .bind(removed)
        .fetch_one(&db)
        .await
        .expect("row");
    assert!(!active, "still off");
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", &uri, &owner.token, Some(code.as_str()), on.clone()).await;
    assert_eq!(st, StatusCode::OK, "{b}");

    let (st, b) = call(&app, "POST", &format!("/v1/admin/staff/{consultant}/active"), Some(plain.token.as_str()), on).await;
    assert_eq!(st, StatusCode::OK, "a consultant needs no step-up: {b}");
    let (st, b) = call(&app, "POST", &uri, Some(plain.token.as_str()), Some(json!({ "active": false }))).await;
    assert_eq!(st, StatusCode::OK, "removing an admin needs no step-up: {b}");
}

/// An owner with no sign-in or alert phone gets no text, and the skip is audited (the owner's only trace of the change).
#[sqlx::test(migrations = "../../migrations")]
async fn an_owner_without_a_phone_has_the_skipped_text_audited(db: PgPool) {
    let owner = insert_staff(&db, "nophone-owner@example.test", "admin", true).await;
    sqlx::query("UPDATE staff SET phone = NULL, alert_phone = NULL WHERE id = $1")
        .bind(owner)
        .execute(&db)
        .await
        .expect("clear");
    let (_app, state) = common::consult_app(db.clone());
    owner::notify(&state, owner, "owner.notice", "사장님 비밀번호가 바뀌었어요").await;
    let skipped: i64 = sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'owner.notice_skipped' AND target = $1")
        .bind(owner.to_string())
        .fetch_one(&db)
        .await
        .expect("count");
    assert_eq!(skipped, 1, "one audit row for the skipped text");
    let queued: i64 = sqlx::query_scalar("SELECT count(*) FROM notification_outbox WHERE kind = 'owner.notice'")
        .fetch_one(&db)
        .await
        .expect("count");
    assert_eq!(queued, 0, "no text was queued");
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_power_changes_need_an_sms_route_on_file(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "no-phone-owner@test.local", true).await;
    let new_admin = json!({ "email": "gated-admin@test.local", "name": "Gated", "role": "admin", "password": "Dahae-gated-admin-2026" });
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff", &owner.token, Some(code.as_str()), Some(new_admin.clone())).await;
    assert_eq!(
        (st, b["error"]["code"].as_str()),
        (StatusCode::CONFLICT, Some("owner_phone_required")),
        "no phone: {b}"
    );
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff", &owner.token, Some(code.as_str()), Some(new_admin.clone())).await;
    assert_eq!(st, StatusCode::FORBIDDEN, "the refused action spent the step-up too: {b}");

    // A sign-in phone is an SMS route too (an alert phone is the other one).
    with_phone(&db, owner.id).await;
    let code = fresh(&app, &owner).await;
    let (st, b) = owner_call(&app, "POST", "/v1/admin/staff", &owner.token, Some(code.as_str()), Some(new_admin)).await;
    assert_eq!(st, StatusCode::OK, "{b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn owner_reset_is_refused_until_the_owner_has_a_phone(db: PgPool) {
    let app = common::app(db.clone());
    let owner = enrolled(&db, &app, "reset-no-phone@test.local", true).await;
    let code = owner::issue_reset_code(&db, owner.id).await.expect("reset code");
    let body = json!({ "email": "reset-no-phone@test.local", "code": code, "new_password": NEW_PASSWORD });
    let (st, b) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, Some(body.clone())).await;
    assert_eq!((st, b["error"]["code"].as_str()), (StatusCode::CONFLICT, Some("owner_phone_required")), "{b}");
    with_phone(&db, owner.id).await;
    let (st, b) = call(&app, "POST", "/v1/auth/staff/owner-reset", None, Some(body)).await;
    assert_eq!(st, StatusCode::OK, "the code was not spent by the refusal: {b}");
}
