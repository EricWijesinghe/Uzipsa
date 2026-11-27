// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Legacy AI chat data: messages in a thread that had AI usage are purged after 180 days, with that usage older than
//! 180 days too. Other chat stays. Needs DATABASE_URL (sqlx::test).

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

async fn message(pool: &PgPool, thread: Uuid, days_old: i64) {
    sqlx::query("INSERT INTO chat_messages (thread_id, sender, kind, body, created_at) VALUES ($1, 'customer', 'text', '{}'::jsonb, $2)")
        .bind(thread)
        .bind(Utc::now() - Duration::days(days_old))
        .execute(pool)
        .await
        .expect("message");
}

async fn ai_call(pool: &PgPool, thread: Uuid, days_old: i64) {
    sqlx::query("INSERT INTO ai_usage (thread_id, model, outcome, created_at) VALUES ($1, 'legacy', 'answered', $2)")
        .bind(thread)
        .bind(Utc::now() - Duration::days(days_old))
        .execute(pool)
        .await
        .expect("usage");
}

async fn count(pool: &PgPool, thread: Uuid) -> i64 {
    sqlx::query_scalar("SELECT count(*) FROM chat_messages WHERE thread_id = $1")
        .bind(thread)
        .fetch_one(pool)
        .await
        .expect("count")
}

#[sqlx::test(migrations = "../../migrations")]
async fn legacy_ai_threads_lose_their_old_messages_and_only_those(pool: PgPool) {
    let c = customer(&app(pool.clone()), &pool, "010-7100-0070").await;
    let ai_thread = thread(&pool, c.user).await;
    let plain_thread = thread(&pool, c.user).await;
    // The AI thread: an old message (purged), a recent one (kept), and AI usage older than 180 days.
    message(&pool, ai_thread, 200).await;
    message(&pool, ai_thread, 10).await;
    ai_call(&pool, ai_thread, 200).await;
    // A thread with no AI usage keeps its old message.
    message(&pool, plain_thread, 200).await;
    let report = retention::purge(&pool, &test_config()).await.expect("purge");
    assert_eq!(report.legacy_ai_messages, 1);
    assert_eq!(count(&pool, ai_thread).await, 1, "only the recent message stays");
    assert_eq!(count(&pool, plain_thread).await, 1, "no AI usage, no purge");
}

#[sqlx::test(migrations = "../../migrations")]
async fn recent_ai_usage_keeps_old_messages(pool: PgPool) {
    let c = customer(&app(pool.clone()), &pool, "010-7100-0071").await;
    let ai_thread = thread(&pool, c.user).await;
    message(&pool, ai_thread, 200).await;
    ai_call(&pool, ai_thread, 10).await;
    let report = retention::purge(&pool, &test_config()).await.expect("purge");
    assert_eq!(report.legacy_ai_messages, 0);
    assert_eq!(count(&pool, ai_thread).await, 1, "the usage is not old enough yet");
}
