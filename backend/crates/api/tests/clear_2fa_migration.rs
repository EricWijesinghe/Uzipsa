// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Migration 9000 clears the second-factor state of a seeded admin that still has 2FA set. Runs the migration's
//! own SQL over that row. Needs DATABASE_URL (sqlx::test).

mod common;

use common::staff_token;
use sqlx::PgPool;
use uuid::Uuid;

const CLEAR_2FA: &str = include_str!("../../../migrations/9000_clear_staff_2fa.sql");

#[sqlx::test(migrations = "../../migrations")]
async fn clear_2fa_migration_clears_second_factor_state(db: PgPool) {
    let (_, id) = staff_token(&db, api::auth::Role::StaffAdmin).await;
    seed_2fa(&db, id).await;

    sqlx::raw_sql(CLEAR_2FA).execute(&db).await.expect("migration 9000 runs");

    let cleared: (bool, bool, bool, bool, bool) = sqlx::query_as(
        "SELECT totp_secret IS NULL, totp_last_step IS NULL, totp_enabled_at IS NULL,
                recovery_confirmed_at IS NULL, stepup_at IS NULL
         FROM staff WHERE id = $1",
    )
    .bind(id)
    .fetch_one(&db)
    .await
    .expect("staff row");
    assert_eq!(cleared, (true, true, true, true, true), "every second-factor column is cleared");

    let codes: i64 = sqlx::query_scalar("SELECT count(*) FROM staff_recovery_codes WHERE staff_id = $1")
        .bind(id)
        .fetch_one(&db)
        .await
        .expect("recovery code count");
    assert_eq!(codes, 0, "recovery codes are gone");

    let (active, password_kept): (bool, bool) = sqlx::query_as("SELECT active, password_hash IS NOT NULL FROM staff WHERE id = $1")
        .bind(id)
        .fetch_one(&db)
        .await
        .expect("staff row");
    assert!(active && password_kept, "the admin row itself stays: password sign-in is not touched");
}

async fn seed_2fa(db: &PgPool, id: Uuid) {
    sqlx::query(
        "UPDATE staff SET totp_secret = 'sealed-secret', totp_last_step = 42, totp_enabled_at = now(),
                recovery_confirmed_at = now(), stepup_at = now()
         WHERE id = $1",
    )
    .bind(id)
    .execute(db)
    .await
    .expect("seeded 2FA state");
    sqlx::query("INSERT INTO staff_recovery_codes (staff_id, code_hash) VALUES ($1, 'hash-one'), ($1, 'hash-two')")
        .bind(id)
        .execute(db)
        .await
        .expect("seeded recovery codes");
}
