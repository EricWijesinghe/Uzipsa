// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Operator settings that used to need the terminal or the database: the Toss payouts switch
//! and the store-build notice (what changed since the last store build).

use super::{audit, brand, business};
use crate::{
    auth::Admin,
    error::{ApiError, ApiResult},
    integrations::{PayoutMode, TOSS_SWITCH_KEY},
    owner,
    state::AppState,
};
use axum::{Json, extract::State};
use chrono::Utc;
use serde::Deserialize;
use serde_json::{Value, json};
use sqlx::PgPool;

const STORE_BUILD_KEY: &str = "store_build";
const MAX_BUILD_URL: usize = 500;

async fn load(db: &PgPool, key: &str) -> Result<Option<Value>, sqlx::Error> {
    sqlx::query_scalar("SELECT value FROM settings WHERE key = $1")
        .bind(key)
        .fetch_optional(db)
        .await
}

async fn save(db: &PgPool, key: &str, value: &Value) -> Result<(), sqlx::Error> {
    sqlx::query("INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()")
        .bind(key)
        .bind(value)
        .execute(db)
        .await
        .map(|_| ())
}

#[derive(Deserialize)]
pub(super) struct SwitchInput {
    on: bool,
}

/// `PUT /setup/payout/switch`: the owner's console switch for Toss payouts (the env `TOSS_PAYOUTS_ENABLED` still works).
/// Switching off while the payout card is in Toss mode would drop the card on reload, so the card goes manual first.
pub(super) async fn put_payout_switch(State(s): State<AppState>, owner::Owner(a): owner::Owner, Json(i): Json<SwitchInput>) -> ApiResult<Json<Value>> {
    let toss_mode = s.providers.integ().payout.as_ref().is_some_and(|p| p.mode == PayoutMode::Toss);
    if !i.on && toss_mode && !crate::integrations::toss_env_enabled() {
        return Err(ApiError::Conflict("payout_in_toss_mode"));
    }
    let value = json!({ "on": i.on, "by": a.id, "at": Utc::now().to_rfc3339() });
    save(&s.db, TOSS_SWITCH_KEY, &value).await?;
    audit(
        &s.db,
        a.role.as_str(),
        Some(a.id),
        "setup.payout_switch",
        TOSS_SWITCH_KEY,
        json!({ "on": i.on }),
    )
    .await?;
    let what = if i.on {
        "토스 지급 스위치를 켰어요"
    } else {
        "토스 지급 스위치를 껐어요"
    };
    owner::notify(&s, a.id, "owner.notice", what).await;
    super::reload(&s).await?;
    Ok(Json(value))
}

fn host_of(url: &str) -> String {
    url.split("://").nth(1).unwrap_or(url).split(['/', ':']).next().unwrap_or_default().to_owned()
}

/// What a store build bakes in: name, icon, colour, app ids, link hosts, API base. Reads the `app_links` and
/// `domains` rows as JSON (no code dependency on their modules); missing rows count as empty.
async fn snapshot(s: &AppState) -> ApiResult<Value> {
    let b = business(&s.db).await?;
    let links = load(&s.db, "app_links").await?.unwrap_or_default();
    let domains = load(&s.db, "domains").await?.unwrap_or_default();
    let mut hosts = vec![host_of(&s.config.public_base_url)];
    let aliases = domains["aliases"].as_array().cloned().unwrap_or_default();
    hosts.extend(aliases.iter().filter_map(|a| a["host"].as_str().map(String::from)));
    Ok(json!({
        "name": brand::name_of(&b),
        "short_name": brand::short_of(&b),
        "store_icon": b["brand_assets"]["store_1024"],
        "primary_color": b["primary_color"],
        "app_ids": { "android": links["android_packages"], "ios": links["ios_bundle_ids"] },
        "app_link_hosts": hosts,
        "api_base": s.config.public_base_url,
    }))
}

/// Items that differ between the last acknowledged build and now, in the console's words.
pub fn changed(old: &Value, now: &Value) -> Vec<&'static str> {
    let differ = |keys: &[&str]| keys.iter().any(|k| old[*k] != now[*k]);
    [
        ("name", &["name", "short_name"][..]),
        ("icon", &["store_icon"][..]),
        ("color", &["primary_color"][..]),
        ("app_ids", &["app_ids"][..]),
        ("domain", &["app_link_hosts", "api_base"][..]),
    ]
    .into_iter()
    .filter(|(_, keys)| differ(keys))
    .map(|(item, _)| item)
    .collect()
}

/// `store_build` in `GET /setup`. The first read stores the current snapshot, so existing installs see no alarm.
pub(super) async fn store_build(s: &AppState) -> ApiResult<Value> {
    let now = snapshot(s).await?;
    let Some(row) = load(&s.db, STORE_BUILD_KEY).await? else {
        sqlx::query("INSERT INTO settings (key, value) VALUES ($1, $2) ON CONFLICT (key) DO NOTHING")
            .bind(STORE_BUILD_KEY)
            .bind(json!({ "snapshot": now }))
            .execute(&s.db)
            .await?;
        return Ok(json!({ "changed": [], "acked_at": null, "build_url": null }));
    };
    Ok(json!({ "changed": changed(&row["snapshot"], &now), "acked_at": row["acked_at"], "build_url": row["build_url"] }))
}

#[derive(Deserialize)]
pub(super) struct AckInput {
    build_url: Option<String>,
}

/// `POST /setup/store-build/ack` (owner): the store build is done; today's values become the new baseline.
pub(super) async fn ack_store_build(State(s): State<AppState>, Admin(a): Admin, Json(i): Json<AckInput>) -> ApiResult<Json<Value>> {
    if !owner::is_owner(&s.db, a.id).await? {
        return Err(ApiError::Forbidden);
    }
    let url = i.build_url.map(|u| u.trim().to_owned()).filter(|u| !u.is_empty());
    if url
        .as_ref()
        .is_some_and(|u| !u.starts_with("https://") || u.len() > MAX_BUILD_URL || u.contains(char::is_whitespace))
    {
        return Err(ApiError::BadRequest("invalid_link"));
    }
    let value = json!({ "snapshot": snapshot(&s).await?, "acked_at": Utc::now().to_rfc3339(), "acked_by": a.id, "build_url": url });
    save(&s.db, STORE_BUILD_KEY, &value).await?;
    audit(&s.db, a.role.as_str(), Some(a.id), "setup.store_build_ack", STORE_BUILD_KEY, json!({})).await?;
    Ok(Json(json!({ "changed": [], "acked_at": value["acked_at"], "build_url": value["build_url"] })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn store_build_diff_names_each_changed_item() {
        let old = json!({"name": "다해", "short_name": "다해", "store_icon": null, "primary_color": "#187A8F",
                         "app_ids": {"android": null, "ios": null}, "app_link_hosts": ["a.kr"], "api_base": "https://a.kr"});
        assert!(changed(&old, &old).is_empty());
        let mut now = old.clone();
        now["short_name"] = json!("반짝");
        now["store_icon"] = json!("/files/x.png");
        now["api_base"] = json!("https://b.kr");
        assert_eq!(changed(&old, &now), vec!["name", "icon", "domain"]);
        assert_eq!(host_of("https://b.kr:8443/x"), "b.kr");
    }
}
