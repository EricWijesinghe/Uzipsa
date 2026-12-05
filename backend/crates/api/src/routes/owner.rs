// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Owner account: claim and transfer of the owner role, alert number, password, sign out everywhere, and the
//! one-time password reset with a server-issued code. Owner-only routes need a password step-up (`owner::Owner`).

use super::audit;
use crate::{
    auth::{self, Admin, Role, live_staff_role},
    error::{ApiError, ApiResult},
    lockout,
    owner::{self, Owner},
    state::AppState,
};
use axum::{
    Json, Router,
    extract::{ConnectInfo, State},
    http::HeaderMap,
    routing::{get, post, put},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::net::SocketAddr;
use uuid::Uuid;

const MAX_PASSWORD_BYTES: usize = 256;
const MAX_CODE_BYTES: usize = 64;
const MAX_EMAIL_BYTES: usize = 320;

pub fn public_routes() -> Router<AppState> {
    Router::new().route("/auth/staff/owner-reset", post(reset_with_code))
}

pub fn admin_routes() -> Router<AppState> {
    Router::new()
        .route("/owner/claim", post(claim))
        .route("/owner/transfer", post(transfer))
        .route("/me/account", get(account))
        .route("/me/alert-phone", put(set_alert_phone))
        .route("/me/password", post(change_password))
        .route("/me/sign-out-all", post(sign_out_all))
}

/// Owner-facing status for the 내 계정 screen. Never includes a full phone number or any code.
async fn account(State(s): State<AppState>, Admin(a): Admin) -> ApiResult<Json<Value>> {
    // `rank`: the owner flag is the developer, whatever the role column says.
    let row: Option<(bool, Option<String>, bool, String)> = sqlx::query_as(
        "SELECT is_owner, alert_phone, EXISTS (SELECT 1 FROM staff WHERE is_owner),
                CASE WHEN is_owner THEN 'developer' WHEN role = 'admin' THEN 'admin' ELSE 'staff' END
         FROM staff WHERE id = $1 AND active",
    )
    .bind(a.id)
    .fetch_optional(&s.db)
    .await?;
    let (is_owner, phone, owner_exists, rank) = row.ok_or(ApiError::Unauthorized)?;
    let sessions: i64 =
        sqlx::query_scalar("SELECT count(DISTINCT family_id) FROM refresh_tokens WHERE subject = $1 AND revoked_at IS NULL AND expires_at > now()")
            .bind(a.id)
            .fetch_one(&s.db)
            .await?;
    Ok(Json(json!({
        "id": a.id,
        "is_owner": is_owner,
        "owner_exists": owner_exists,
        "rank": rank,
        "alert_phone_masked": phone.as_deref().map(owner::mask_phone),
        "active_sessions": sessions,
    })))
}

/// Claims the owner role. Allowed only while no owner exists, and only with the claimant's own password step-up.
async fn claim(State(s): State<AppState>, headers: HeaderMap, Admin(a): Admin) -> ApiResult<Json<Value>> {
    if live_staff_role(&s.db, a.id).await? != Role::StaffAdmin {
        return Err(ApiError::Forbidden);
    }
    crate::routes::require_owner_stepup(&s, &a, &headers).await?;
    let mut tx = s.db.begin().await?;
    // An owner row left inactive still holds the single-owner slot; release it so the claim can go through.
    sqlx::query("UPDATE staff SET is_owner = FALSE WHERE is_owner AND NOT active")
        .execute(&mut *tx)
        .await?;
    // The partial unique index is the real guard: a racing claim gets 409 from the database.
    let claimed = sqlx::query("UPDATE staff SET is_owner = TRUE WHERE id = $1 AND active AND NOT EXISTS (SELECT 1 FROM staff WHERE is_owner)")
        .bind(a.id)
        .execute(&mut *tx)
        .await
        .map_err(|e| super::auth::conflict_on_unique(e, "owner_exists"))?;
    if claimed.rows_affected() == 0 {
        return Err(ApiError::Conflict("owner_exists"));
    }
    tx.commit().await?;
    audit(&s.db, "staff", Some(a.id), "owner.claimed", &a.id.to_string(), json!({})).await?;
    Ok(Json(json!({ "ok": true })))
}

#[derive(Deserialize)]
struct TransferInput {
    to: Uuid,
}

/// Hands the owner role to another active admin, as one transaction. Needs the owner's password step-up.
async fn transfer(State(s): State<AppState>, headers: HeaderMap, Admin(a): Admin, Json(req): Json<TransferInput>) -> ApiResult<Json<Value>> {
    if req.to == a.id {
        return Err(ApiError::BadRequest("owner_transfer_self"));
    }
    owner::require_owner(&s, a, &headers).await?;
    owner::require_owner_sms(&s.db, a.id).await?;
    let target_ok: bool = sqlx::query_scalar("SELECT EXISTS (SELECT 1 FROM staff WHERE id = $1 AND role = 'admin' AND active AND NOT is_owner)")
        .bind(req.to)
        .fetch_one(&s.db)
        .await?;
    if !target_ok {
        return Err(ApiError::BadRequest("owner_target_invalid"));
    }
    let mut tx = s.db.begin().await?;
    let released = sqlx::query("UPDATE staff SET is_owner = FALSE WHERE id = $1 AND is_owner")
        .bind(a.id)
        .execute(&mut *tx)
        .await?;
    let moved = sqlx::query("UPDATE staff SET is_owner = TRUE WHERE id = $1 AND role = 'admin' AND active")
        .bind(req.to)
        .execute(&mut *tx)
        .await?;
    // Returning early drops the transaction, which rolls back the release as well.
    if released.rows_affected() != 1 || moved.rows_affected() != 1 {
        return Err(ApiError::BadRequest("owner_target_invalid"));
    }
    tx.commit().await?;
    audit(&s.db, "staff", Some(a.id), "owner.transferred", &req.to.to_string(), json!({})).await?;
    owner::notify(&s, a.id, "owner.notice", "소유자 권한을 다른 관리자에게 넘겼어요").await;
    Ok(Json(json!({ "ok": true })))
}

#[derive(Deserialize)]
struct PhoneInput {
    phone: String,
}

/// Sets the SMS number for owner alerts. The number it replaces is told by SMS when possible. A dead phone
/// must not lock the owner out, so a failed notice is logged and audited, and the change still happens.
async fn set_alert_phone(State(s): State<AppState>, Owner(a): Owner, Json(req): Json<PhoneInput>) -> ApiResult<Json<Value>> {
    let phone = auth::normalize_phone(&req.phone).ok_or(ApiError::BadRequest("invalid_phone"))?;
    let old: Option<String> = sqlx::query_scalar("SELECT alert_phone FROM staff WHERE id = $1")
        .bind(a.id)
        .fetch_optional(&s.db)
        .await?
        .flatten();
    let old_notified = match &old {
        Some(old) => notify_old_number(&s, old, &phone).await,
        None => false,
    };
    sqlx::query("UPDATE staff SET alert_phone = $2 WHERE id = $1")
        .bind(a.id)
        .bind(&phone)
        .execute(&s.db)
        .await?;
    let detail = json!({ "had_previous": old.is_some(), "old_notified": old_notified });
    audit(&s.db, "staff", Some(a.id), "owner.alert_phone_changed", &a.id.to_string(), detail).await?;
    Ok(Json(json!({ "ok": true, "alert_phone_masked": owner::mask_phone(&phone) })))
}

/// Best-effort SMS to the number being replaced. `false` when it could not be sent (logged, never fatal).
async fn notify_old_number(s: &AppState, old: &str, new_phone: &str) -> bool {
    let text = format!(
        "[{}] 소유자 알림 번호가 {}(으)로 바뀌었어요. 본인이 아니라면 바로 알려 주세요.",
        super::setup::brand::short_brand(&s.db).await,
        owner::mask_phone(new_phone)
    );
    match s.providers.send_sms(old, &text).await {
        Ok(()) => true,
        Err(_) => {
            tracing::warn!("owner alert phone: the previous number could not be notified");
            false
        }
    }
}

#[derive(Deserialize)]
struct PasswordInput {
    current_password: String,
    new_password: String,
}

/// Changes the owner's password. The current password is the re-entry, so no step-up token is needed. Every
/// session ends, including this one: sign in again with the new password. A wrong current password counts
/// against the owner lockout.
async fn change_password(
    State(s): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Admin(a): Admin,
    Json(req): Json<PasswordInput>,
) -> ApiResult<Json<Value>> {
    if req.current_password.len() > MAX_PASSWORD_BYTES {
        return Err(ApiError::BadRequest("wrong_password"));
    }
    auth::check_password_policy(&req.new_password).map_err(ApiError::BadRequest)?;
    if a.role != Role::StaffAdmin || !owner::is_owner(&s.db, a.id).await? {
        return Err(ApiError::Forbidden);
    }
    let ip = owner::client_ip(&s, Some(peer.ip()), &headers);
    let keys = lockout::keys("owner", ip, &a.id.to_string());
    s.lockout.delay(&keys).await?;
    s.lockout.check(&keys).await?;
    let hash: String = sqlx::query_scalar("SELECT password_hash FROM staff WHERE id = $1")
        .bind(a.id)
        .fetch_one(&s.db)
        .await?;
    if !auth::verify_password_blocking(req.current_password, hash).await? {
        owner::record_failure(&s, a.id, ip).await?;
        return Err(ApiError::BadRequest("wrong_password"));
    }
    s.lockout.success(&keys).await?;
    let new_hash = auth::hash_password_blocking(req.new_password).await?;
    let mut tx = s.db.begin().await?;
    sqlx::query("UPDATE staff SET password_hash = $2 WHERE id = $1")
        .bind(a.id)
        .bind(new_hash)
        .execute(&mut *tx)
        .await?;
    owner::end_sessions_tx(&mut tx, a.id).await?;
    tx.commit().await?;
    audit(&s.db, "staff", Some(a.id), "owner.password_changed", &a.id.to_string(), json!({})).await?;
    owner::notify(&s, a.id, "owner.notice", "사장님 비밀번호가 바뀌었어요").await;
    Ok(Json(json!({ "ok": true })))
}

/// Ends every session of the owner, this one included.
async fn sign_out_all(State(s): State<AppState>, Owner(a): Owner) -> ApiResult<Json<Value>> {
    let mut tx = s.db.begin().await?;
    owner::end_sessions_tx(&mut tx, a.id).await?;
    tx.commit().await?;
    audit(&s.db, "staff", Some(a.id), "owner.sessions_ended", &a.id.to_string(), json!({})).await?;
    Ok(Json(json!({ "ok": true })))
}

#[derive(Deserialize)]
struct ResetInput {
    email: String,
    /// One-time code from `api owner-reset`, run on the server.
    code: String,
    new_password: String,
}

/// Forgotten owner password: the owner proves access to the server with a one-time code from `api owner-reset`
/// and sets a new password. The lockout clears and every session ends. A wrong email, wrong code or expired
/// code all give the same answer and count against the lockout.
async fn reset_with_code(
    State(s): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<ResetInput>,
) -> ApiResult<Json<Value>> {
    if req.code.len() > MAX_CODE_BYTES || req.email.len() > MAX_EMAIL_BYTES {
        return Err(ApiError::BadRequest("reset_code_invalid"));
    }
    auth::check_password_policy(&req.new_password).map_err(ApiError::BadRequest)?;
    let keys = lockout::keys("owner_reset", owner::client_ip(&s, Some(peer.ip()), &headers), &req.email);
    s.lockout.delay(&keys).await?;
    s.lockout.check(&keys).await?;
    let owner_id: Option<Uuid> = sqlx::query_scalar("SELECT id FROM staff WHERE lower(email) = lower($1) AND active AND is_owner")
        .bind(req.email.trim())
        .fetch_optional(&s.db)
        .await?;
    let done = match owner_id {
        Some(id) => {
            owner::require_owner_sms(&s.db, id).await?;
            reset_password(&s, id, &req.code, &req.new_password).await?
        }
        None => false,
    };
    if !done {
        s.lockout.failure(&keys).await?;
        return Err(ApiError::BadRequest("reset_code_invalid"));
    }
    s.lockout.success(&keys).await?;
    Ok(Json(json!({ "ok": true })))
}

/// Burns the reset code, sets the new password, clears the account lock and the sign-in lockout and ends every
/// session, in one transaction. `false` when the code is not valid. The code is checked before the slow hash, so a wrong code
/// answers as fast as an unknown email.
async fn reset_password(s: &AppState, staff: Uuid, code: &str, new_password: &str) -> ApiResult<bool> {
    let code_hash = owner::code_hash(code);
    let live: bool =
        sqlx::query_scalar("SELECT EXISTS (SELECT 1 FROM owner_reset_codes WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL AND expires_at > now())")
            .bind(staff)
            .bind(&code_hash)
            .fetch_one(&s.db)
            .await?;
    if !live {
        return Ok(false);
    }
    let new_hash = auth::hash_password_blocking(new_password.to_owned()).await?;
    let mut tx = s.db.begin().await?;
    // The used_at guard still burns the code once: a racing second reset finds no row.
    let used = sqlx::query("UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND code_hash = $2 AND used_at IS NULL AND expires_at > now()")
        .bind(staff)
        .bind(&code_hash)
        .execute(&mut *tx)
        .await?
        .rows_affected();
    if used != 1 {
        return Ok(false);
    }
    sqlx::query("UPDATE staff SET password_hash = $2, failed_logins = 0, locked_until = NULL WHERE id = $1")
        .bind(staff)
        .bind(new_hash)
        .execute(&mut *tx)
        .await?;
    // The sign-in lockout too (`lockout::keys("staff", ip, email)`), or the owner still gets 429 with the new password.
    sqlx::query(
        "DELETE FROM auth_lockouts USING staff WHERE staff.id = $1
         AND (key = 'staff:' || lower(staff.email) OR (starts_with(key, 'staff-ip:') AND substr(key, strpos(key, '|') + 1) = lower(staff.email)))",
    )
    .bind(staff)
    .execute(&mut *tx)
    .await?;
    owner::end_sessions_tx(&mut tx, staff).await?;
    tx.commit().await?;
    audit(&s.db, "staff", Some(staff), "owner.password_reset", &staff.to_string(), json!({})).await?;
    owner::notify(s, staff, "owner.notice", "사장님 비밀번호가 서버 코드로 다시 설정됐어요").await;
    Ok(true)
}
