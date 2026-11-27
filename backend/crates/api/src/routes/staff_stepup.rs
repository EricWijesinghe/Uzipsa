// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Step-up for sensitive staff actions: the signed-in staff member enters the password again and gets a
//! short-lived token, sent back as `X-Step-Up`. It belongs to that caller, dies when the sessions end
//! (epoch), and is never renewed. Wrong passwords count against the same lockout as sign-in.

use super::auth::{clear_staff_failures, record_staff_failure};
use crate::{
    auth::{self, Auth, Staff},
    error::{ApiError, ApiResult},
    lockout,
    state::AppState,
};
use axum::{
    Json, Router,
    extract::{ConnectInfo, State},
    http::HeaderMap,
    routing::post,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::net::SocketAddr;

pub const STEP_UP_HEADER: &str = "x-step-up";

pub fn routes() -> Router<AppState> {
    Router::new().route("/auth/staff/step-up", post(step_up))
}

#[derive(Deserialize)]
struct StepUpInput {
    password: String,
}

/// Signed-in staff proves the password again for sensitive actions. Sign-in does not count.
async fn step_up(
    State(s): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Staff(st): Staff,
    Json(req): Json<StepUpInput>,
) -> ApiResult<Json<Value>> {
    let row: Option<(String, String, bool, i32)> =
        sqlx::query_as("SELECT email, password_hash, COALESCE(locked_until > now(), FALSE), session_epoch FROM staff WHERE id = $1 AND active")
            .bind(st.id)
            .fetch_optional(&s.db)
            .await?;
    let (email, hash, locked, epoch) = row.ok_or(ApiError::Unauthorized)?;
    let keys = lockout::keys("staff", lockout::ip_of(&s, peer, &headers), &email);
    s.lockout.delay(&keys).await?;
    s.lockout.check(&keys).await?;
    if locked {
        return Err(ApiError::RateLimited);
    }
    let ok = req.password.len() <= auth::MAX_PASSWORD_BYTES && auth::verify_password_blocking(req.password, hash).await?;
    if !ok {
        if s.lockout.failure(&keys).await? {
            crate::ops::auth_abuse(&s.db, "staff_lockout").await;
        }
        record_staff_failure(&s, st.id, "staff.stepup_failed").await?;
        // 400, not 401: a wrong password here must not read as an expired session.
        return Err(ApiError::BadRequest("wrong_password"));
    }
    clear_staff_failures(&s, st.id).await?;
    s.lockout.success(&keys).await?;
    super::audit(&s.db, "staff", Some(st.id), "staff.stepup", "staff", json!({})).await?;
    Ok(Json(json!({
        "stepup_token": auth::issue_stepup(&s.config.jwt_secret, st.id, epoch)?,
        "valid_minutes": auth::STEPUP_TTL_MIN,
    })))
}

/// Sensitive staff actions (exports, payouts, owner actions) need a step-up token from this caller, for
/// the current session epoch, held by an active admin. Always on.
pub async fn require_recent_stepup(s: &AppState, caller: &Auth, headers: &HeaderMap) -> ApiResult<()> {
    let token = headers
        .get(STEP_UP_HEADER)
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
        .filter(|v| !v.is_empty())
        .ok_or(ApiError::StepUpRequired)?;
    let (sub, ep) = auth::verify_stepup(&s.config.jwt_keys(), token).map_err(|_| ApiError::StepUpRequired)?;
    if sub != caller.id {
        return Err(ApiError::StepUpRequired);
    }
    let live: Option<i32> = sqlx::query_scalar("SELECT session_epoch FROM staff WHERE id = $1 AND active AND role = 'admin'")
        .bind(sub)
        .fetch_optional(&s.db)
        .await?;
    if live == Some(ep) { Ok(()) } else { Err(ApiError::StepUpRequired) }
}
