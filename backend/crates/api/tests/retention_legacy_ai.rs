// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Legacy AI chat data: AI-written replies (staff sender, no staff id, `body.ai`) are purged after 180 days. Human
//! messages in the same thread stay. Needs DATABASE_URL (sqlx::test).

mod common;

use api::retention;
use chrono::{Duration, Utc};
use common::{app, customer, test_config};
use sqlx::PgPool;
use uuid::Uuid;

async fn thread(pool: &PgPool, user: Uuid) -> Uuid {
    sqlx::query_scalar("INSERT INTO chat_threads (audience, user_id, topic) VALUES ('customer', $1, 'support') RETURNING id")
        .bind(user)
        .fetch_one(pool)
        .await
        .expect("thread")
}

/// Inserts one chat message `days_old` days ago. `sender_id` is set for human staff, None for AI replies.
async fn message(pool: &PgPool, thread: Uuid, sender: &str, sender_id: Option<Uuid>, body: &str, days_old: i64) {
    sqlx::query("INSERT INTO chat_messages (thread_id, sender, sender_id, kind, body, created_at) VALUES ($1, $2, $3, 'text', $4::jsonb, $5)")
        .bind(thread)
        .bind(sender)
        .bind(sender_id)
        .bind(body)
        .bind(Utc::now() - Duration::days(days_old))
        .execute(pool)
        .await
        .expect("message");
}

async fn ai_reply(pool: &PgPool, thread: Uuid, days_old: i64) {
    message(pool, thread, "staff", None, r#"{"text":"legacy","ai":true}"#, days_old).await;
}

async fn count(pool: &PgPool, thread: Uuid) -> i64 {
    sqlx::query_scalar("SELECT count(*) FROM chat_messages WHERE thread_id = $1")
        .bind(thread)
        .fetch_one(pool)
        .await
        .expect("count")
}

#[sqlx::test(migrations = "../../migrations")]
async fn old_ai_replies_are_purged_and_human_messages_in_the_same_thread_stay(pool: PgPool) {
    let c = customer(&app(pool.clone()), &pool, "010-7100-0070").await;
    let t = thread(&pool, c.user).await;
    ai_reply(&pool, t, 200).await;
    ai_reply(&pool, t, 10).await;
    message(&pool, t, "customer", Some(c.user), r#"{"text":"hi"}"#, 200).await;
    message(&pool, t, "staff", Some(Uuid::now_v7()), r#"{"text":"human"}"#, 200).await;
    // An old staff message with the ai flag but a staff id is human-written: kept.
    message(&pool, t, "staff", Some(Uuid::now_v7()), r#"{"text":"x","ai":true}"#, 200).await;
    let report = retention::purge(&pool, &test_config()).await.expect("purge");
    assert_eq!(report.legacy_ai_messages, 1);
    assert_eq!(count(&pool, t).await, 4, "only the old AI reply goes");
}

#[sqlx::test(migrations = "../../migrations")]
async fn old_customer_messages_in_a_thread_without_ai_stay(pool: PgPool) {
    let c = customer(&app(pool.clone()), &pool, "010-7100-0071").await;
    let t = thread(&pool, c.user).await;
    message(&pool, t, "customer", Some(c.user), r#"{"text":"hi"}"#, 200).await;
    let report = retention::purge(&pool, &test_config()).await.expect("purge");
    assert_eq!(report.legacy_ai_messages, 0);
    assert_eq!(count(&pool, t).await, 1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn recent_ai_replies_are_kept(pool: PgPool) {
    let c = customer(&app(pool.clone()), &pool, "010-7100-0072").await;
    let t = thread(&pool, c.user).await;
    ai_reply(&pool, t, 10).await;
    let report = retention::purge(&pool, &test_config()).await.expect("purge");
    assert_eq!(report.legacy_ai_messages, 0);
    assert_eq!(count(&pool, t).await, 1, "not old enough yet");
}
