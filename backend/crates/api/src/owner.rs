// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Owner (소유자) gates. The owner is the one staff admin who changes accounts, staff roles and host settings.
//! Every owner-only request carries a password step-up token (`X-Step-Up`). The owner flag is read live,
//! never from the token, and is checked before the step-up so a non-owner is never asked for a password.

use crate::entropy;
use crate::{
    auth::{self, Auth, Role},
    error::{ApiError, ApiResult},
    lockout,
    routes::require_owner_stepup,
    sms_outbox::{self, Message},
    state::AppState,
};
use axum::{
    extract::FromRequestParts,
    http::{HeaderMap, request::Parts},
};
use data_encoding::BASE32_NOPAD;
use serde_json::json;
use sqlx::{PgPool, Postgres, Transaction};
use std::net::IpAddr;
use uuid::Uuid;

/// One-time reset codes live one hour (`api owner-reset`).
pub const RESET_CODE_TTL_MIN: i32 = 60;
const CODE_BYTES: usize = 10;

/// Owner-only request: an admin token, the live owner flag, and a valid step-up token.
#[derive(Debug, Clone, Copy)]
pub struct Owner(pub Auth);

impl FromRequestParts<AppState> for Owner {
    type Rejection = ApiError;
    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self, Self::Rejection> {
        let auth = Auth::from_request_parts(parts, state).await?;
        require_owner(state, auth, &parts.headers).await?;
        Ok(Self(auth))
    }
}

/// Live owner flag of an active staff row.
pub async fn is_owner(db: &PgPool, staff: Uuid) -> ApiResult<bool> {
    Ok(sqlx::query_scalar("SELECT is_owner FROM staff WHERE id = $1 AND active")
        .bind(staff)
        .fetch_optional(db)
        .await?
        .unwrap_or(false))
}

/// Client address for lockout keys (forwarded headers count only behind a trusted proxy).
pub fn client_ip(s: &AppState, peer: Option<IpAddr>, headers: &HeaderMap) -> IpAddr {
    let fwd = headers.get("x-forwarded-for").and_then(|v| v.to_str().ok());
    lockout::request_ip(s.config.trusted_proxy, peer, fwd)
}

/// Owner gate: admin role and live owner flag (403) first, then the caller's step-up token (403 `stepup_required`).
pub async fn require_owner(s: &AppState, auth: Auth, headers: &HeaderMap) -> ApiResult<()> {
    if auth.role != Role::StaffAdmin || !is_owner(&s.db, auth.id).await? {
        return Err(ApiError::Forbidden);
    }
    require_owner_stepup(s, &auth, headers).await
}

/// Owner-power changes (make an admin, transfer, owner reset, payout not sent) need an out-of-band text route to the
/// owner: the sign-in or alert phone. Owner SMS is the only alert that leaves the system, so without one they wait.
pub async fn require_owner_sms(db: &PgPool, owner: Uuid) -> ApiResult<()> {
    let has_route: bool = sqlx::query_scalar("SELECT COALESCE(NULLIF(phone, ''), NULLIF(alert_phone, '')) IS NOT NULL FROM staff WHERE id = $1 AND active")
        .bind(owner)
        .fetch_optional(db)
        .await?
        .unwrap_or(false);
    if has_route { Ok(()) } else { Err(ApiError::Conflict("owner_phone_required")) }
}

/// Counts a failed owner action (a wrong current password) against the owner lockout.
pub async fn record_failure(s: &AppState, staff: Uuid, ip: IpAddr) -> ApiResult<()> {
    s.lockout.failure(&lockout::keys("owner", ip, &staff.to_string())).await.map(|_| ())
}

/// Texts the owner about an owner-power change, on the sign-in phone and on the alert phone when it is set
/// and different. Best effort: the change is already made, so a failure is only logged.
pub async fn notify(s: &AppState, owner: Uuid, kind: &str, what: &str) {
    let row: sqlx::Result<Option<(Option<String>, Option<String>)>> = sqlx::query_as("SELECT phone, alert_phone FROM staff WHERE id = $1")
        .bind(owner)
        .fetch_optional(&s.db)
        .await;
    let (phone, alert) = match row {
        Ok(r) => r.unwrap_or_default(),
        Err(e) => {
            tracing::warn!(error = %e, "owner phone not read; owner text skipped");
            return;
        }
    };
    let mut to: Vec<String> = phone.into_iter().chain(alert).collect();
    to.dedup();
    if to.is_empty() {
        tracing::warn!("owner has no phone on file; owner text skipped");
        // No text goes out, so leave a row the console can show: the owner otherwise never learns of the change.
        if let Err(e) = crate::routes::audit(&s.db, "system", None, "owner.notice_skipped", &owner.to_string(), json!({ "kind": kind })).await {
            tracing::warn!(error = %e, "owner text skip not audited");
        }
        return;
    }
    let text = format!("{what}. 본인이 하지 않았다면 바로 확인하세요.");
    for p in &to {
        if let Err(e) = sms_outbox::enqueue(s, None, p, kind, Message::Sms(&text)).await {
            tracing::warn!(error = %e, "owner text not queued");
        }
    }
}

/// Ends every session of a staff member inside `tx`: the epoch moves on (access tokens stop at the next
/// request), every refresh token is revoked and unspent socket tickets are deleted.
pub async fn end_sessions_tx(tx: &mut Transaction<'_, Postgres>, staff: Uuid) -> Result<(), sqlx::Error> {
    sqlx::query("DELETE FROM realtime_tickets WHERE subject = $1")
        .bind(staff)
        .execute(&mut **tx)
        .await?;
    sqlx::query("UPDATE staff SET session_epoch = session_epoch + 1 WHERE id = $1")
        .bind(staff)
        .execute(&mut **tx)
        .await?;
    sqlx::query("UPDATE refresh_tokens SET revoked_at = now() WHERE subject = $1 AND revoked_at IS NULL")
        .bind(staff)
        .execute(&mut **tx)
        .await?;
    Ok(())
}

/// Random code shown once, grouped for reading: XXXX-XXXX-XXXX-XXXX.
pub fn new_code() -> String {
    let mut bytes = [0u8; CODE_BYTES];
    entropy::fill(&mut bytes);
    let raw = BASE32_NOPAD.encode(&bytes);
    raw.as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap_or_default())
        .collect::<Vec<_>>()
        .join("-")
}

/// Input form does not matter: case, spaces and dashes are ignored.
pub fn normalize_code(code: &str) -> String {
    code.chars().filter(|c| c.is_ascii_alphanumeric()).map(|c| c.to_ascii_uppercase()).collect()
}

/// Stored form of a code: SHA-256 of its normalised text.
pub fn code_hash(code: &str) -> String {
    auth::sha256_hex(normalize_code(code).as_bytes())
}

/// Masks a Korean mobile number for display: 010-****-5678.
pub fn mask_phone(digits: &str) -> String {
    if digits.len() < 10 || !digits.is_ascii() {
        return "***".into();
    }
    format!("{}-****-{}", &digits[..3], &digits[digits.len() - 4..])
}

/// Issues the one-time reset code for the owner. Earlier unused codes are voided. Only the hash is stored.
pub async fn issue_reset_code(db: &PgPool, staff: Uuid) -> Result<String, sqlx::Error> {
    let code = new_code();
    let mut tx = db.begin().await?;
    sqlx::query("UPDATE owner_reset_codes SET used_at = now() WHERE staff_id = $1 AND used_at IS NULL")
        .bind(staff)
        .execute(&mut *tx)
        .await?;
    sqlx::query("INSERT INTO owner_reset_codes (staff_id, code_hash, expires_at) VALUES ($1, $2, now() + make_interval(mins => $3))")
        .bind(staff)
        .bind(code_hash(&code))
        .bind(RESET_CODE_TTL_MIN)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(code)
}

/// `api owner-reset`: prints a one-time code for the current owner. Run on the server (SSH or the desktop helper).
pub async fn reset_cli() -> i32 {
    let config = match crate::config::Config::from_env() {
        Ok(c) => c,
        Err(e) => return fail(&format!("config: {e}")),
    };
    let db = match sqlx::postgres::PgPoolOptions::new().max_connections(2).connect(&config.database_url).await {
        Ok(db) => db,
        Err(e) => return fail(&format!("database: {e}")),
    };
    if let Err(e) = crate::migrate(&db).await {
        return fail(&format!("migrate: {e}"));
    }
    let owner: Option<(Uuid, String, bool)> = match sqlx::query_as("SELECT id, email, active FROM staff WHERE is_owner").fetch_optional(&db).await {
        Ok(row) => row,
        Err(e) => return fail(&format!("database: {e}")),
    };
    let Some((id, email, active)) = owner else {
        return fail("no owner is set; the owner claims it from the console while no owner exists");
    };
    // The reset sign-in only accepts an active account. Reactivating here is the server operator's call, not an API route.
    if !active && let Err(e) = sqlx::query("UPDATE staff SET active = TRUE WHERE id = $1").bind(id).execute(&db).await {
        return fail(&format!("database: {e}"));
    }
    match issue_reset_code(&db, id).await {
        Ok(code) => {
            if !active {
                println!("the owner account was inactive and has been reactivated");
            }
            println!("owner: {email}");
            println!("reset code: {code}");
            println!("Valid for one hour, one use. On the console sign-in screen, choose the password reset and enter it with a new password.");
            0
        }
        Err(e) => fail(&format!("database: {e}")),
    }
}

fn fail(msg: &str) -> i32 {
    eprintln!("error: {msg}");
    1
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_are_grouped_and_hash_ignores_form() {
        let code = new_code();
        assert_eq!(code.len(), 19, "{code}");
        assert_eq!(code.matches('-').count(), 3);
        assert_eq!(code_hash(&code.to_lowercase()), code_hash(&code.replace('-', " ")));
        assert_ne!(new_code(), new_code());
    }

    #[test]
    fn reset_code_lives_one_hour() {
        assert_eq!(RESET_CODE_TTL_MIN, 60);
    }

    #[test]
    fn phone_is_masked_to_first_three_and_last_four() {
        assert_eq!(mask_phone("01012345678"), "010-****-5678");
        assert_eq!(mask_phone("0101"), "***");
    }
}
