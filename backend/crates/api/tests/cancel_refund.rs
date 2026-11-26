// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Cancellation refunds against the fake Toss API with DEV_MODE off: concurrent cancels refund once, a
//! cancel that loses to a completion refunds nothing, a retry after a lost commit does not refund twice,
//! staff money actions check the live role, and the saved-card routes (booking, tip, waitlist accept)
//! charge on the Toss 자동결제 MID in production. Needs DATABASE_URL (sqlx::test).

mod common;

use api::{auth::Role, util::Refund};
use axum::{Router, http::StatusCode};
use common::{
    Customer, book, call, customer, prod_app_toss, seed_catalog, staff_token,
    toss::{self, Shared},
    toss_saved_card, verified_pro,
};
use serde_json::{Value, json};
use sqlx::PgPool;
use std::time::Duration;
use uuid::Uuid;

/// The saved-card provider code: Toss charges saved cards on its 자동결제 MID.
const PROVIDER: &str = "tosspayments_billing";

struct World {
    prod: Router,
    state: api::state::AppState,
    gateway: Shared,
    c: Customer,
}

/// A customer signed in on the dev router (OTP), then everything else on the production router, paying with a
/// card saved on Toss.
async fn world(pool: &PgPool, phone: &str) -> World {
    seed_catalog(pool).await;
    let dev = common::app(pool.clone());
    let c = customer(&dev, pool, phone).await;
    let (base, gateway) = toss::start().await;
    let env = prod_app_toss(pool.clone(), &base, true).await;
    let card = toss_saved_card(pool, &gateway, c.user).await;
    World {
        prod: env.app,
        state: env.state,
        gateway,
        c: Customer { card, ..c },
    }
}
/// Free 3+ days ahead; 50% for anything closer.
async fn fee_inside_three_days(db: &PgPool) {
    let policy = json!({ "tiers": [{ "min_days": 3, "percent": 0 }, { "min_days": -100, "percent": 50 }], "min_fee": 0, "reschedule_min_days": 2 });
    sqlx::query("INSERT INTO settings (key, value) VALUES ('cancel_policy', $1) ON CONFLICT (key) DO UPDATE SET value = $1")
        .bind(sqlx::types::Json(policy))
        .execute(db)
        .await
        .expect("policy");
}

/// (paid, refunded, provider payment id) of the booking's one payment.
async fn payment_row(db: &PgPool, booking: Uuid) -> (i64, i64, String) {
    sqlx::query_as("SELECT amount, refunded_amount, provider_tx_id FROM payments WHERE booking_id = $1 AND provider = 'tosspayments_billing'")
        .bind(booking)
        .fetch_one(db)
        .await
        .expect("payment")
}

async fn status_of(db: &PgPool, booking: Uuid) -> i16 {
    sqlx::query_scalar("SELECT status FROM bookings WHERE id = $1")
        .bind(booking)
        .fetch_one(db)
        .await
        .expect("booking")
}

async fn cancel_audits(db: &PgPool, booking: Uuid) -> i64 {
    sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'booking.cancel' AND target = $1")
        .bind(booking.to_string())
        .fetch_one(db)
        .await
        .expect("audit")
}

async fn refund_audits(db: &PgPool, booking: Uuid) -> i64 {
    sqlx::query_scalar("SELECT count(*) FROM audit_log WHERE action = 'payment.refund' AND data->>'booking' = $1")
        .bind(booking.to_string())
        .fetch_one(db)
        .await
        .expect("audit")
}

/// Every cancel sent to Toss, as (paymentKey path, body).
fn cancels(g: &Shared) -> Vec<(String, Value)> {
    g.lock().expect("gateway").calls_of("cancel").into_iter().map(|c| (c.path, c.body)).collect()
}

/// The amount Toss still holds for an order (`balanceAmount`).
fn balance(g: &Shared, order: &str) -> i64 {
    g.lock().expect("gateway").orders[order]["balanceAmount"].as_i64().expect("balance")
}

/// Sets what Toss still holds for an order, as if a cancel landed outside this request.
fn set_balance(g: &Shared, order: &str, left: i64) {
    g.lock().expect("gateway").orders.get_mut(order).expect("charged")["balanceAmount"] = json!(left);
}

fn ok_and_refused(a: StatusCode, b: StatusCode) {
    let oks = [a, b].iter().filter(|s| **s == StatusCode::OK).count();
    assert_eq!(oks, 1, "exactly one cancel wins: {a} / {b}");
}

#[sqlx::test(migrations = "../../migrations")]
async fn concurrent_late_cancels_refund_the_capped_amount_once(pool: PgPool) {
    let w = world(&pool, "010-7100-0001").await;
    fee_inside_three_days(&pool).await;
    let (id, _) = book(&w.prod, &w.c, 2, None).await;
    let (paid, _, pid) = payment_row(&pool, id).await;
    let (_, preview) = call(&w.prod, "GET", &format!("/v1/bookings/{id}/cancel-preview"), Some(w.c.token.as_str()), None).await;
    let fee = preview["fee"].as_i64().expect("fee");
    assert!(fee > 0, "late cancel carries a fee: {preview}");

    let uri = format!("/v1/bookings/{id}/cancel");
    let body = json!({ "accepted_fee": fee });
    let tok = Some(w.c.token.as_str());
    let ((a, _), (b, _)) = tokio::join!(
        call(&w.prod, "POST", &uri, tok, Some(body.clone())),
        call(&w.prod, "POST", &uri, tok, Some(body))
    );

    ok_and_refused(a, b);
    let sent = cancels(&w.gateway);
    assert_eq!(sent.len(), 1, "one provider cancel: {sent:?}");
    assert_eq!(sent[0].0, format!("/v1/payments/pk_{pid}/cancel"), "the paymentKey comes from the lookup");
    assert_eq!(sent[0].1["cancelAmount"].as_i64(), Some(paid - fee), "the capped refund");
    assert_eq!(
        sent[0].1["refundableAmount"].as_i64(),
        Some(paid),
        "amount - refunded_amount before this cancel"
    );
    assert_eq!(payment_row(&pool, id).await.1, paid - fee);
    assert_eq!(cancel_audits(&pool, id).await, 1);
    // The refund's own audit row commits in the same transaction as the money move: one per refund.
    assert_eq!(refund_audits(&pool, id).await, 1, "one payment.refund row for the one refund");
    assert_eq!(status_of(&pool, id).await, -1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn customer_and_staff_cancelling_at_once_refund_once(pool: PgPool) {
    let w = world(&pool, "010-7100-0002").await;
    fee_inside_three_days(&pool).await;
    let (id, _) = book(&w.prod, &w.c, 2, None).await;
    let (paid, _, _) = payment_row(&pool, id).await;
    let (_, preview) = call(&w.prod, "GET", &format!("/v1/bookings/{id}/cancel-preview"), Some(w.c.token.as_str()), None).await;
    let fee = preview["fee"].as_i64().expect("fee");
    let (staff, _) = staff_token(&pool, Role::StaffConsultant).await;

    let (customer_uri, staff_uri) = (format!("/v1/bookings/{id}/cancel"), format!("/v1/admin/bookings/{id}/cancel"));
    let customer_cancel = call(&w.prod, "POST", &customer_uri, Some(w.c.token.as_str()), Some(json!({ "accepted_fee": fee })));
    let staff_cancel = call(&w.prod, "POST", &staff_uri, Some(staff.as_str()), Some(json!({})));
    let ((a, _), (b, _)) = tokio::join!(customer_cancel, staff_cancel);

    ok_and_refused(a, b);
    assert_eq!(cancels(&w.gateway).len(), 1, "one provider cancel");
    let refunded = payment_row(&pool, id).await.1;
    assert!(refunded == paid || refunded == paid - fee, "one of the two refunds, never both: {refunded}");
    assert_eq!(cancel_audits(&pool, id).await, 1);
}

/// Waits until some backend of this test database is blocked on a row lock.
async fn until_lock_waiter(db: &PgPool) {
    for _ in 0..200 {
        let waiting: i64 = sqlx::query_scalar("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")
            .fetch_one(db)
            .await
            .expect("activity");
        if waiting > 0 {
            return;
        }
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
    panic!("the cancel never reached the booking lock");
}

#[sqlx::test(migrations = "../../migrations")]
async fn cancel_that_loses_to_a_completion_refunds_nothing(pool: PgPool) {
    let w = world(&pool, "010-7100-0003").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    // The completion holds the booking row; the cancel queues behind it.
    let mut completion = pool.begin().await.expect("tx");
    sqlx::query("SELECT 1 FROM bookings WHERE id = $1 FOR UPDATE")
        .bind(id)
        .execute(&mut *completion)
        .await
        .expect("lock");
    let (app, token) = (w.prod.clone(), w.c.token.clone());
    let pending = tokio::spawn(async move { call(&app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(token.as_str()), Some(json!({}))).await });
    until_lock_waiter(&pool).await;
    sqlx::query("UPDATE bookings SET status = 3, completed_at = now() WHERE id = $1")
        .bind(id)
        .execute(&mut *completion)
        .await
        .expect("complete");
    completion.commit().await.expect("commit");

    let (st, body) = pending.await.expect("cancel task");
    assert_eq!(st, StatusCode::CONFLICT, "{body}");
    assert_eq!(body["error"]["code"], "booking_changed", "{body}");
    assert!(cancels(&w.gateway).is_empty(), "no money moved");
    assert_eq!(payment_row(&pool, id).await.1, 0);
    assert_eq!(status_of(&pool, id).await, 3);
}

/// One Toss batch in `state` holding this booking's pending settlement. Returns the batch id.
async fn toss_batch_for(db: &PgPool, booking: Uuid, state: &str) -> Uuid {
    let pro: Uuid = sqlx::query_scalar("INSERT INTO pros (phone, name, team_name, status) VALUES ('01071000101', 'pro', 'team', 'verified') RETURNING id")
        .fetch_one(db)
        .await
        .expect("pro");
    let batch: Uuid = sqlx::query_scalar(
        "INSERT INTO payouts (pro_id, payout_date, amount, items, provider, state, bank, holder, account_enc, account_last4)
         VALUES ($1, '2026-11-10', 80000, 1, 'toss', $2, 'x', 'x', 'x', '0000') RETURNING id",
    )
    .bind(pro)
    .bind(state)
    .fetch_one(db)
    .await
    .expect("batch");
    sqlx::query(
        "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state, payout_id)
         VALUES ($1, $2, 100000, 20000, 80000, '2026-11-10', 'pending', $3)",
    )
    .bind(pro)
    .bind(booking)
    .bind(batch)
    .execute(db)
    .await
    .expect("settlement");
    batch
}

/// A send that is already at Toss must stop the cancel before the refund is sent. The cancel waits on the batch
/// lock first; the old order refunded, then found the batch sent and rolled back.
#[sqlx::test(migrations = "../../migrations")]
async fn cancel_never_refunds_while_a_toss_batch_send_is_in_flight(pool: PgPool) {
    let w = world(&pool, "010-7100-0004").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let before = status_of(&pool, id).await;
    let batch = toss_batch_for(&pool, id, "requested").await;

    // The send holds the batch row while it calls Toss; the cancel must queue behind it.
    let mut sending = pool.begin().await.expect("tx");
    sqlx::query("SELECT id FROM payouts WHERE id = $1 FOR UPDATE")
        .bind(batch)
        .execute(&mut *sending)
        .await
        .expect("lock");
    let (app, token) = (w.prod.clone(), w.c.token.clone());
    let pending = tokio::spawn(async move { call(&app, "POST", &format!("/v1/bookings/{id}/cancel"), Some(token.as_str()), Some(json!({}))).await });
    until_lock_waiter(&pool).await;
    sqlx::query("UPDATE payouts SET state = 'sent', attempts = 1, provider_transfer_id = 'tp_race' WHERE id = $1")
        .bind(batch)
        .execute(&mut *sending)
        .await
        .expect("sent");
    sending.commit().await.expect("commit");

    let (st, body) = pending.await.expect("cancel task");
    assert_eq!(
        (st, body["error"]["code"].as_str()),
        (StatusCode::CONFLICT, Some("settlement_in_transfer")),
        "{body}"
    );
    assert!(cancels(&w.gateway).is_empty(), "no refund while the settlement is with Toss");
    assert_eq!(payment_row(&pool, id).await.1, 0, "nothing refunded");
    assert_eq!(status_of(&pool, id).await, before, "the job stays as it was");
}

#[sqlx::test(migrations = "../../migrations")]
async fn queued_refund_asks_the_provider_only_while_the_balance_is_the_amount(pool: PgPool) {
    let w = world(&pool, "010-7100-0011").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, pid) = payment_row(&pool, id).await;
    let refund = api::util::refund_durably(&w.state, PROVIDER, &pid, paid, None).await;
    assert_eq!(refund, Refund::Done);
    let sent = cancels(&w.gateway);
    let (_, body) = sent.last().expect("one cancel");
    assert_eq!(body["refundableAmount"], json!(paid), "a queued refund names the balance it expects");
    assert_eq!(balance(&w.gateway, &pid), 0);
}

#[sqlx::test(migrations = "../../migrations")]
async fn retry_after_a_lost_commit_does_not_refund_twice(pool: PgPool) {
    let w = world(&pool, "010-7100-0004").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, pid) = payment_row(&pool, id).await;
    // An earlier cancel landed at Toss, but its DB commit was lost.
    set_balance(&w.gateway, &pid, 0);

    let (st, body) = call(&w.prod, "POST", &format!("/v1/bookings/{id}/cancel"), Some(w.c.token.as_str()), Some(json!({}))).await;
    assert_eq!(st, StatusCode::OK, "{body}");
    assert!(
        cancels(&w.gateway).is_empty(),
        "the balance shows the earlier cancel landed: nothing is sent again"
    );
    assert_eq!(balance(&w.gateway, &pid), 0, "refunded once at the provider");
    assert_eq!(payment_row(&pool, id).await.1, paid, "and recorded once");
    assert_eq!(status_of(&pool, id).await, -1);
}

#[sqlx::test(migrations = "../../migrations")]
async fn deactivated_or_demoted_staff_cannot_move_money(pool: PgPool) {
    let w = world(&pool, "010-7100-0005").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let before = status_of(&pool, id).await;
    let (consultant, consultant_id) = staff_token(&pool, Role::StaffConsultant).await;
    sqlx::query("UPDATE staff SET active = false WHERE id = $1")
        .bind(consultant_id)
        .execute(&pool)
        .await
        .expect("deactivate");
    let (st, _) = call(
        &w.prod,
        "POST",
        &format!("/v1/admin/bookings/{id}/cancel"),
        Some(consultant.as_str()),
        Some(json!({})),
    )
    .await;
    assert_eq!(st, StatusCode::UNAUTHORIZED, "a deactivated token is refused within its TTL");
    assert!(cancels(&w.gateway).is_empty());
    assert_eq!(status_of(&pool, id).await, before);

    let (admin, admin_id) = staff_token(&pool, Role::StaffAdmin).await;
    sqlx::query("UPDATE staff SET role = 'consultant' WHERE id = $1")
        .bind(admin_id)
        .execute(&pool)
        .await
        .expect("demote");
    let today = api::util::today_kst();
    let (st, _) = call(
        &w.prod,
        "POST",
        "/v1/admin/settlements/run-payouts",
        Some(admin.as_str()),
        Some(json!({ "date": today })),
    )
    .await;
    assert_eq!(st, StatusCode::FORBIDDEN, "a demoted owner's admin token cannot run payouts");
}

#[sqlx::test(migrations = "../../migrations")]
async fn tip_charges_the_saved_card_through_toss(pool: PgPool) {
    let w = world(&pool, "010-7100-0006").await;
    let (id, _) = book(&w.prod, &w.c, 20, None).await;
    let (_, pro) = verified_pro(&common::app(pool.clone()), &pool, "010-7100-0106").await;
    sqlx::query("UPDATE bookings SET status = 3, pro_id = $2, completed_at = now() WHERE id = $1")
        .bind(id)
        .bind(pro)
        .execute(&pool)
        .await
        .expect("complete");
    sqlx::query(
        "INSERT INTO settlements (pro_id, booking_id, gross, fee, net, payout_date, state) VALUES ($1, $2, 100000, 20000, 80000, '2026-03-10', 'pending')",
    )
    .bind(pro)
    .bind(id)
    .execute(&pool)
    .await
    .expect("settlement");

    let (st, body) = call(
        &w.prod,
        "POST",
        &format!("/v1/bookings/{id}/tip"),
        Some(w.c.token.as_str()),
        Some(json!({ "amount": 5000, "payment_method_id": w.c.card })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{body}");
    let tip_pid: String =
        sqlx::query_scalar("SELECT provider_tx_id FROM payments WHERE booking_id = $1 AND kind = 'tip' AND provider = 'tosspayments_billing'")
            .bind(id)
            .fetch_one(&pool)
            .await
            .expect("tip payment");
    let charged = w.gateway.lock().expect("gateway").orders[&tip_pid]["totalAmount"].as_i64();
    assert_eq!(charged, Some(5000));
}

#[sqlx::test(migrations = "../../migrations")]
async fn waitlist_accept_charges_the_saved_card_through_toss(pool: PgPool) {
    let w = world(&pool, "010-7100-0007").await;
    sqlx::query("INSERT INTO slot_capacity (start_hour, capacity) VALUES (9, 1) ON CONFLICT (start_hour) DO UPDATE SET capacity = 1")
        .execute(&pool)
        .await
        .expect("capacity");
    let (first, _) = book(&w.prod, &w.c, 20, None).await;
    let second = customer(&common::app(pool.clone()), &pool, "010-7100-0107").await;
    let second = Customer {
        card: toss_saved_card(&pool, &w.gateway, second.user).await,
        ..second
    };
    let visit = api::util::today_kst() + chrono::Duration::days(20);
    let join = json!({ "service_code": "studio", "address_id": second.address, "visit_date": visit, "start_hour": 9, "visit_notes": {}, "payment_method_id": second.card });
    let (st, joined) = call(&w.prod, "POST", "/v1/waitlist", Some(second.token.as_str()), Some(join)).await;
    assert_eq!(st, StatusCode::OK, "{joined}");
    let entry = joined["id"].as_str().expect("entry").to_string();
    let (st, body) = call(
        &w.prod,
        "POST",
        &format!("/v1/bookings/{first}/cancel"),
        Some(w.c.token.as_str()),
        Some(json!({})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{body}");

    let (st, accepted) = call(
        &w.prod,
        "POST",
        &format!("/v1/waitlist/{entry}/accept"),
        Some(second.token.as_str()),
        Some(json!({ "payment_method_id": second.card })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{accepted}");
    let booking: Uuid = accepted["booking_id"].as_str().expect("booking").parse().expect("uuid");
    let (paid, _, pid) = payment_row(&pool, booking).await;
    assert_eq!(balance(&w.gateway, &pid), paid);
}

/// (actor_role, actor_id) of every payment.refund row written for the booking.
async fn refund_actors(db: &PgPool, booking: Uuid) -> Vec<(String, Option<Uuid>)> {
    sqlx::query_as("SELECT actor_role, actor_id FROM audit_log WHERE action = 'payment.refund' AND data->>'booking' = $1 ORDER BY created_at, id")
        .bind(booking.to_string())
        .fetch_all(db)
        .await
        .expect("refund audit")
}

#[sqlx::test(migrations = "../../migrations")]
async fn staff_cancel_refund_names_the_staff_member(pool: PgPool) {
    let w = world(&pool, "010-7100-0006").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, _) = payment_row(&pool, id).await;
    let (admin, admin_id) = staff_token(&pool, Role::StaffAdmin).await;

    let (st, body) = call(
        &w.prod,
        "POST",
        &format!("/v1/admin/bookings/{id}/cancel"),
        Some(admin.as_str()),
        Some(json!({})),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{body}");
    assert_eq!(refund_actors(&pool, id).await, vec![("staff".to_string(), Some(admin_id))]);
    assert_eq!(payment_row(&pool, id).await.1, paid);
}

#[sqlx::test(migrations = "../../migrations")]
async fn staff_case_refund_names_the_staff_member(pool: PgPool) {
    let w = world(&pool, "010-7100-0007").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, _) = payment_row(&pool, id).await;
    let case: Uuid = sqlx::query_scalar(
        "INSERT INTO cases (booking_id, kind, source, reporter_role, summary, sla_due_at) VALUES ($1, 'no_show', 'no_show', 'system', 'refund', now()) RETURNING id",
    )
    .bind(id)
    .fetch_one(&pool)
    .await
    .expect("case");
    let (admin, admin_id) = staff_token(&pool, Role::StaffAdmin).await;

    let (st, body) = call(
        &w.prod,
        "PUT",
        &format!("/v1/admin/cases/{case}"),
        Some(admin.as_str()),
        Some(json!({ "refund_amount": paid })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{body}");
    assert_eq!(refund_actors(&pool, id).await, vec![("staff".to_string(), Some(admin_id))]);
    assert_eq!(payment_row(&pool, id).await.1, paid);
}

async fn case_for(db: &PgPool, booking: Uuid) -> Uuid {
    sqlx::query_scalar(
        "INSERT INTO cases (booking_id, kind, source, reporter_role, summary, sla_due_at) VALUES ($1, 'complaint', 'manual', 'system', 'refund', now()) RETURNING id",
    )
    .bind(booking)
    .fetch_one(db)
    .await
    .expect("case")
}

/// A case refund on a job whose settlement may be at Toss is refused before the refund is sent, and the claim is
/// released so staff can refund once Toss settles the batch. Both refusal states: sent, and the owner's not-sent.
#[sqlx::test(migrations = "../../migrations")]
async fn case_refund_is_refused_while_the_settlement_is_at_toss(pool: PgPool) {
    let w = world(&pool, "010-7100-0008").await;
    let (admin, _) = staff_token(&pool, Role::StaffAdmin).await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let batch = toss_batch_for(&pool, id, "sent").await;
    let case = case_for(&pool, id).await;
    for setup in [
        "UPDATE payouts SET provider_transfer_id = 'tp_sent' WHERE id = $1",
        "UPDATE payouts SET state = 'failed', failure_reason = 'declined', owner_not_sent_at = now() WHERE id = $1",
    ] {
        sqlx::query(setup).bind(batch).execute(&pool).await.expect("batch state");
        let (st, body) = call(
            &w.prod,
            "PUT",
            &format!("/v1/admin/cases/{case}"),
            Some(admin.as_str()),
            Some(json!({ "refund_amount": 5000 })),
        )
        .await;
        assert_eq!(
            (st, body["error"]["code"].as_str()),
            (StatusCode::CONFLICT, Some("settlement_in_transfer")),
            "{setup}: {body}"
        );
        assert!(cancels(&w.gateway).is_empty(), "{setup}: no refund sent");
        assert_eq!(payment_row(&pool, id).await.1, 0, "{setup}: nothing refunded");
        let (amount, linked): (i64, Option<Uuid>) =
            sqlx::query_as("SELECT p.amount, s.payout_id FROM settlements s JOIN payouts p ON p.id = $1 WHERE s.booking_id = $2")
                .bind(batch)
                .bind(id)
                .fetch_one(&pool)
                .await
                .expect("batch");
        assert_eq!((amount, linked), (80_000, Some(batch)), "{setup}: batch untouched");
        let claim: Option<Value> = sqlx::query_scalar("SELECT outcome->'refund' FROM cases WHERE id = $1")
            .bind(case)
            .fetch_one(&pool)
            .await
            .expect("case");
        assert_eq!(claim, None, "{setup}: the claim is released so a later refund can run");
    }
}

/// A batch nobody has sent gives the job back before the refund, so staff can then hold its settlement.
#[sqlx::test(migrations = "../../migrations")]
async fn case_refund_takes_the_job_out_of_an_unsent_batch(pool: PgPool) {
    let w = world(&pool, "010-7100-0009").await;
    let (admin, _) = staff_token(&pool, Role::StaffAdmin).await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let batch = toss_batch_for(&pool, id, "requested").await;
    let case = case_for(&pool, id).await;

    let (st, body) = call(
        &w.prod,
        "PUT",
        &format!("/v1/admin/cases/{case}"),
        Some(admin.as_str()),
        Some(json!({ "refund_amount": 5000, "hold_settlement": true })),
    )
    .await;
    assert_eq!(st, StatusCode::OK, "{body}");
    assert_eq!(payment_row(&pool, id).await.1, 5000);
    let (state, linked): (String, Option<Uuid>) = sqlx::query_as("SELECT state, payout_id FROM settlements WHERE booking_id = $1")
        .bind(id)
        .fetch_one(&pool)
        .await
        .expect("settlement");
    assert_eq!((state.as_str(), linked), ("held", None), "detached, then held");
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM payouts WHERE id = $1")
        .bind(batch)
        .fetch_one(&pool)
        .await
        .expect("batch");
    assert_eq!(left, 0, "the emptied batch is gone");
}

#[sqlx::test(migrations = "../../migrations")]
async fn failed_refund_audit_rolls_back_the_local_refund(pool: PgPool) {
    let w = world(&pool, "010-7100-0008").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let before = status_of(&pool, id).await;
    sqlx::query("CREATE FUNCTION refuse_refund_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'audit unavailable'; END $$")
        .execute(&pool)
        .await
        .expect("guard function");
    sqlx::query("CREATE TRIGGER refuse_refund_audit BEFORE INSERT ON audit_log FOR EACH ROW WHEN (NEW.action = 'payment.refund') EXECUTE FUNCTION refuse_refund_audit()")
        .execute(&pool)
        .await
        .expect("guard trigger");

    let (st, _) = call(&w.prod, "POST", &format!("/v1/bookings/{id}/cancel"), Some(w.c.token.as_str()), Some(json!({}))).await;
    assert_ne!(st, StatusCode::OK, "the cancel fails when its refund cannot be recorded");
    // The gateway accepted the refund before the local write failed: only our record rolls back.
    assert_eq!(cancels(&w.gateway).len(), 1, "the provider call happened first");
    assert_eq!(payment_row(&pool, id).await.1, 0, "the local refund rolled back");
    assert_eq!(status_of(&pool, id).await, before, "the booking did not change");
    assert!(refund_actors(&pool, id).await.is_empty());
}

#[sqlx::test(migrations = "../../migrations")]
async fn refused_queued_refund_goes_to_staff_instead_of_retrying(pool: PgPool) {
    let w = world(&pool, "010-7100-0012").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, pid) = payment_row(&pool, id).await;
    // A cancel made in the Toss console moved the balance after the payment was recorded.
    set_balance(&w.gateway, &pid, paid - 1_000);
    let state = w.state.clone();

    assert_eq!(api::util::refund_durably(&state, PROVIDER, &pid, paid, None).await, Refund::Pending);
    let (attempts, review): (i32, bool) = sqlx::query_as("SELECT attempts, review_required FROM refund_queue")
        .fetch_one(&pool)
        .await
        .expect("row");
    assert_eq!((attempts, review), (1, true), "refused once, then parked for staff");
    let cases: i64 = sqlx::query_scalar("SELECT count(*) FROM cases WHERE kind = 'payment_dispute' AND source = 'provider'")
        .fetch_one(&pool)
        .await
        .expect("cases");
    assert_eq!(cases, 1, "a staff case says why the refund stopped");

    sqlx::query("UPDATE refund_queue SET next_at = now()").execute(&pool).await.expect("due");
    assert_eq!(
        api::routes::checkout_recon::drain_refunds(&state).await.expect("drain"),
        0,
        "the drain leaves it to staff"
    );
    assert!(cancels(&w.gateway).is_empty(), "the moved balance is seen on the lookup: no cancel is sent");
}

/// A booking paid through PortOne before Toss-only still cancels: nothing is sent to any gateway, the payment stays
/// paid here, and staff get one case (with the `payment_stuck` alert) to refund it in the PortOne console.
#[sqlx::test(migrations = "../../migrations")]
async fn cancelling_a_booking_paid_through_portone_goes_to_staff_for_a_console_refund(pool: PgPool) {
    let w = world(&pool, "010-7100-0020").await;
    let (id, _) = book(&w.prod, &w.c, 10, None).await;
    let (paid, _, tx) = payment_row(&pool, id).await;
    sqlx::query("UPDATE payments SET provider = 'portone' WHERE booking_id = $1")
        .bind(id)
        .execute(&pool)
        .await
        .expect("legacy payment");
    let (admin, _) = staff_token(&pool, Role::StaffAdmin).await;

    let (st, body) = call(
        &w.prod,
        "POST",
        &format!("/v1/admin/bookings/{id}/cancel"),
        Some(admin.as_str()),
        Some(json!({})),
    )
    .await;

    assert_eq!(st, StatusCode::OK, "{body}");
    assert_eq!(status_of(&pool, id).await, -1, "the booking is cancelled");
    assert!(cancels(&w.gateway).is_empty(), "nothing is sent to Toss for a PortOne payment");
    let (status, refunded): (String, i64) = sqlx::query_as("SELECT status, refunded_amount FROM payments WHERE booking_id = $1")
        .bind(id)
        .fetch_one(&pool)
        .await
        .expect("payment");
    assert_eq!((status.as_str(), refunded), ("paid", 0), "no money moved here, so the books say so");
    assert_eq!(refund_audits(&pool, id).await, 0);
    let summaries: Vec<String> = sqlx::query_scalar("SELECT summary FROM cases WHERE booking_id = $1 AND kind = 'payment_dispute' AND source = 'provider'")
        .bind(id)
        .fetch_all(&pool)
        .await
        .expect("cases");
    assert_eq!(summaries.len(), 1, "{summaries:?}");
    assert!(
        summaries[0].contains(&tx) && summaries[0].contains(&paid.to_string()),
        "names the transaction and amount: {}",
        summaries[0]
    );
    let stuck: i64 = sqlx::query_scalar("SELECT count(*) FROM ops_failures WHERE integration = 'payment_stuck' AND code = 'retired_gateway'")
        .fetch_one(&pool)
        .await
        .expect("alert");
    assert_eq!(stuck, 1);
}
