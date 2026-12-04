// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Consult-first booking (Uzipsa V1). Every service starts as a consultation request with no payment. Staff answer
//! with a payment request in the chat (final price, visit date and start hour; `admin::send_quote`), which holds the
//! slot's seat until it is paid or expires. The customer may put one coupon on it and pays the rest in full, once.
//! A minute pass cancels unpaid requests at their deadline through the normal cancel path, closes unpriced requests
//! the day after their wished date, and completes paid visits without a partner the day after the visit.
//! The windows and limits are owner settings (`settings_registry`, group `business`).

use super::{
    audit,
    booking_core::{BookingBody, Prepared, fixed_peak_bps, load_coupon, lock_slot, next_number, stored_counts},
    bookings::{Actor, BookingRow, SystemCancel, apply_cancel_as, load_booking, owned},
    catalog::{addon_lines, load_formula, load_peak_config},
    chat, growth,
};
use crate::{
    auth::Customer,
    crypto,
    error::{ApiError, ApiResult},
    ratelimit::within_quota,
    realtime::{Recipient, notify},
    safety::take_entry,
    settings_registry,
    state::AppState,
    util::{KST_TODAY, VISIT_START, best_effort, today_kst},
};
use axum::{
    Json,
    extract::{Path, State},
};
use chrono::{DateTime, NaiveDate, Utc};
use domain::{Won, booking::BookingStatus, pricing::price_booking_with, quote::QuoteAnswers, schedule::check_date};
use serde::Deserialize;
use serde_json::json;
use std::time::Duration;
use tokio::task::JoinHandle;
use uuid::Uuid;

/// Services priced from the move questionnaire: their request must carry the answers.
const ANSWERS_REQUIRED: [&str; 2] = ["move_out", "move_in"];
const PASS_EVERY: Duration = Duration::from_secs(60);
/// Bookings one pass handles per rule; the rest wait for the next minute.
const BATCH: i64 = 200;
const SYSTEM: Actor<'static> = Actor { role: "system", id: None };

/// Whether the consult-first flow is on (owner setting `consult_first`).
pub async fn enabled(s: &AppState) -> ApiResult<bool> {
    settings_registry::get_flag(&s.db, &s.config, "consult_first").await
}

/// What a request asks for, priced as an estimate only: nothing here is charged.
struct Ask {
    answers: Option<QuoteAnswers>,
    estimate: Option<i64>,
    minutes: Option<i32>,
    peak: i64,
    unit_counts: Option<Vec<i16>>,
}

/// The estimate shown to staff: the catalogue price (with the slot's peak, without coupons or offers) for fixed and
/// counts services, the formula for questionnaire answers. A quote service other than a move may come without
/// answers in the consult-first flow (no estimate; staff ask in the chat).
async fn ask(s: &AppState, b: &BookingBody, prep: &Prepared) -> ApiResult<Ask> {
    let service = &prep.service;
    if !service.is_quote() {
        let peak = fixed_peak_bps(&s.db, b.visit_date, b.start_hour).await?;
        let price = price_booking_with(service, b.unit_index, &b.counts, None, peak, Utc::now())?;
        return Ok(Ask {
            answers: None,
            estimate: Some(price.total.0),
            minutes: Some(i32::try_from(price.minutes).map_err(|_| ApiError::BadRequest("invalid_request"))?),
            peak: 0,
            unit_counts: stored_counts(service, b)?,
        });
    }
    let Some(sent) = b.answers.clone() else {
        if ANSWERS_REQUIRED.contains(&service.code.as_str()) {
            return Err(ApiError::BadRequest("answers_required"));
        }
        return Ok(Ask {
            answers: None,
            estimate: None,
            minutes: None,
            peak: 0,
            unit_counts: None,
        });
    };
    let answers = domain::quote::fixed_answers_for(&service.code, sent.with_home_building());
    let addons = addon_lines(&s.db, &answers).await?;
    let start = domain::peak::kst_to_utc(b.visit_date, u32::from(b.start_hour)).ok_or(ApiError::BadRequest("invalid_slot"))?;
    let peak = domain::peak::peak_surcharge(&load_peak_config(&s.db).await?, start);
    let est = load_formula(&s.db).await?.estimate_with_addons(&answers, peak.bps, &addons)?;
    Ok(Ask {
        answers: Some(answers),
        estimate: Some(est.total.0),
        minutes: None,
        peak: est.peak.0,
        unit_counts: None,
    })
}

/// A consultation request: status 0, no price, no payment, no seat (only a full wished slot is refused). Opens the
/// customer's chat with the request card and tells staff. At most `max_open_quote_requests` open (status 0) per customer.
/// With `consult_first` off only an app built before pay-now comes here, for a fixed or unit service.
pub(crate) async fn create(s: &AppState, user: Uuid, b: &BookingBody, prep: &Prepared) -> ApiResult<Uuid> {
    // Anything needing its own pool connection is read before the locks are taken.
    let ask = ask(s, b, prep).await?;
    let limit = settings_registry::get(&s.db, &s.config, "max_open_quote_requests").await?;
    let mut notes = prep.notes.clone();
    let access_code = take_entry(&mut notes).map(|code| crypto::encrypt(&s.config.data_key, crypto::aad::ACCESS_CODE, &code));
    let mut tx = s.db.begin().await?;
    // Per-customer lock first: two concurrent requests cannot both pass the open-request count.
    sqlx::query("SELECT pg_advisory_xact_lock(hashtext($1))")
        .bind(format!("quote-user:{user}"))
        .execute(&mut *tx)
        .await?;
    let open: i64 = sqlx::query_scalar("SELECT count(*) FROM bookings WHERE user_id = $1 AND status = 0")
        .bind(user)
        .fetch_one(&mut *tx)
        .await?;
    if !within_quota(open, limit) {
        return Err(ApiError::Conflict("too_many_open_requests"));
    }
    lock_slot(&mut tx, b.visit_date, b.start_hour, None).await?;
    let id = Uuid::now_v7();
    let number = next_number(&mut tx).await?;
    sqlx::query(
        "INSERT INTO bookings (id, number, user_id, service_code, unit_index, unit_counts, address, district_code, visit_date, start_hour, minutes, status,
           answers, estimate, visit_notes, access_code_enc, household, peak_surcharge)
         VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,0,$12,$13,$14,$15,$16,$17)",
    )
    .bind(id)
    .bind(&number)
    .bind(user)
    .bind(&prep.service.code)
    .bind(b.unit_index.map(|u| u as i16))
    .bind(&ask.unit_counts)
    .bind(&prep.snapshot)
    .bind(&prep.district_code)
    .bind(b.visit_date)
    .bind(i16::from(b.start_hour))
    .bind(ask.minutes)
    .bind(ask.answers.as_ref().map(sqlx::types::Json))
    .bind(ask.estimate)
    .bind(&notes)
    .bind(access_code)
    .bind(&prep.household)
    .bind(ask.peak)
    .execute(&mut *tx)
    .await?;
    let thread = chat::booking_thread(&mut tx, "customer", user, id, &prep.service.code).await?;
    let sys = chat::insert_message(&mut tx, thread, "system", None, "system", json!({ "code": "consultation_received" })).await?;
    let card = chat::insert_message(
        &mut tx,
        thread,
        "system",
        None,
        "card",
        json!({
            "booking_id": id, "service_code": prep.service.code, "visit_date": b.visit_date, "start_hour": b.start_hour,
            "answers": ask.answers, "estimate": ask.estimate, "unit_index": b.unit_index, "counts": ask.unit_counts,
        }),
    )
    .await?;
    tx.commit().await?;
    best_effort("broadcast", chat::broadcast_message(s, &sys)).await;
    best_effort("broadcast", chat::broadcast_message(s, &card)).await;
    best_effort(
        "notify",
        notify(
            s,
            Recipient::Staff,
            "booking.quote_requested",
            "상담 요청",
            &number,
            json!({ "booking_id": id }),
        ),
    )
    .await;
    Ok(id)
}

/// The visit slot of a payment request: the one staff give (date and hour together), else the requested one. In the
/// consult-first flow, and whenever staff give one, it must be bookable (tomorrow up to the booking horizon) and start
/// within the owner's visit hours. Any hour in those visit hours is valid, not only the hours of the public slot
/// list: the seats of an hour are its `slot_capacity` row, and an hour with no row has no seat limit.
pub(crate) async fn request_slot(s: &AppState, b: &BookingRow, date: Option<NaiveDate>, hour: Option<u8>, consult_first: bool) -> ApiResult<(NaiveDate, u8)> {
    let (date, hour, given) = match (date, hour) {
        (Some(d), Some(h)) => (d, h, true),
        (None, None) => (
            b.visit_date,
            u8::try_from(b.start_hour).map_err(|_| ApiError::BadRequest("invalid_slot"))?,
            false,
        ),
        _ => return Err(ApiError::BadRequest("invalid_slot")),
    };
    // Always: a window that already started (a kept slot whose visit has begun) cannot take a payment.
    check_date(today_kst(), date)?;
    if consult_first || given {
        let start = settings_registry::get(&s.db, &s.config, "visit_hour_start").await?;
        let end = settings_registry::get(&s.db, &s.config, "visit_hour_end").await?;
        if !(start..=end).contains(&i64::from(hour)) {
            return Err(ApiError::BadRequest("invalid_slot"));
        }
    }
    Ok((date, hour))
}

/// Hours a new payment request stays payable (owner setting `payment_request_hours`).
pub(crate) async fn request_hours(s: &AppState) -> ApiResult<i64> {
    settings_registry::get(&s.db, &s.config, "payment_request_hours").await
}

/// The share of the price a new payment request asks for now (owner settings `deposit_mode` and `deposit_percent`), or
/// `None` when it asks for the whole price (`deposit_mode` full, the default).
pub(crate) async fn deposit_percent(s: &AppState) -> ApiResult<Option<i64>> {
    if settings_registry::get_text(&s.db, &s.config, "deposit_mode").await? != "percent" {
        return Ok(None);
    }
    Ok(Some(settings_registry::get(&s.db, &s.config, "deposit_percent").await?))
}

/// `percent` of the price rounded to 100 won, at least 100 won and never more than the price.
pub(crate) fn deposit_for(price: Won, percent: i64) -> Won {
    let share = price.times_bps(percent * 100).round100();
    if share.0 < 100 { Won(price.0.min(100)) } else { share.min(price) }
}

/// Amount due now once a coupon of `discount` is on a request sent with `percent`: the coupon comes off the 잔금 first,
/// and only the part larger than the 잔금 lowers the deposit.
pub(crate) fn deposit_after_coupon(price: i64, percent: i64, discount: i64) -> i64 {
    deposit_for(Won(price), percent).0.min(price - discount).max(0)
}

#[derive(Deserialize)]
pub(crate) struct CouponChoice {
    /// The coupon to use on this payment; null takes the chosen one off.
    coupon_id: Option<Uuid>,
}

/// POST /bookings/{id}/coupon: puts one of the customer's coupons on an open payment request (or takes it off). The
/// amount due (`deposit`) becomes the price less the coupon (never below 0); both pay paths charge exactly that. The
/// coupon is held by the request until it is paid (then used), cancelled, expired or re-sent (then given back).
pub(crate) async fn apply_coupon(
    State(s): State<AppState>,
    Customer(a): Customer,
    Path(id): Path<Uuid>,
    Json(c): Json<CouponChoice>,
) -> ApiResult<Json<BookingRow>> {
    owned(&s, a.id, id).await?;
    let mut tx = s.db.begin().await?;
    // One coupon change per customer at a time: two requests swapping coupons cannot deadlock on each other's rows.
    sqlx::query("SELECT pg_advisory_xact_lock(hashtext($1))")
        .bind(format!("coupon-user:{}", a.id))
        .execute(&mut *tx)
        .await?;
    // Booking row before coupon rows, as in send_quote and the cancel path.
    type Row = (i16, Option<i64>, Option<i64>, i64, Option<DateTime<Utc>>, String, Option<i16>);
    let (status, price, due, discount, pay_due, service_code, percent): Row =
        sqlx::query_as("SELECT status, final_price, deposit, discount, pay_due_at, service_code, deposit_percent FROM bookings WHERE id = $1 FOR UPDATE")
            .bind(id)
            .fetch_one(&mut *tx)
            .await?;
    if status != BookingStatus::Consultation.as_i16() {
        return Err(ApiError::Conflict("already_confirmed"));
    }
    let (Some(price), Some(due)) = (price, due) else {
        return Err(ApiError::Conflict("quote_not_sent"));
    };
    if pay_due.is_some_and(|d| d <= Utc::now()) {
        return Err(ApiError::Conflict("payment_request_expired"));
    }
    // A quote paid in two parts (deposit, then balance) takes no coupon, unless it was sent with deposit_mode percent.
    if percent.is_none() && due + discount < price {
        return Err(ApiError::Conflict("coupon_not_allowed"));
    }
    sqlx::query("UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    let discount = match c.coupon_id {
        Some(cid) => {
            let coupon = load_coupon(&mut tx, a.id, cid, true).await?;
            let off = coupon.discount_for(Won(price), &service_code, Utc::now())?;
            sqlx::query("UPDATE coupons SET used_booking_id = $2 WHERE id = $1")
                .bind(cid)
                .bind(id)
                .execute(&mut *tx)
                .await?;
            off.0
        }
        None => 0,
    };
    let due = match percent {
        Some(p) => deposit_after_coupon(price, i64::from(p), discount),
        None => price - discount,
    };
    sqlx::query("UPDATE bookings SET coupon_id = $2, discount = $3, deposit = $4, updated_at = now() WHERE id = $1")
        .bind(id)
        .bind(c.coupon_id)
        .bind(discount)
        .bind(due)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    s.hub.send(Recipient::Staff, "booking.updated", json!({ "booking_id": id }));
    Ok(Json(load_booking(&s.db, id).await?))
}

/// Chat line, rewards and the review request once a visit is completed by staff or by the next-day pass.
pub(crate) async fn finish_visit(s: &AppState, b: &BookingRow) {
    best_effort("referral", growth::reward_in_own_tx(&s.db, b.id)).await;
    if let Some(t) = b.thread_id {
        best_effort("chat", chat::post_system(s, t, "job_completed", json!({}))).await;
    }
    best_effort(
        "notify",
        notify(
            s,
            Recipient::User(b.user_id),
            "booking.completed",
            "청소가 끝났어요",
            "어떠셨나요? 후기를 남겨 주세요",
            json!({ "booking_id": b.id, "status": BookingStatus::Completed.as_i16() }),
        ),
    )
    .await;
    request_balance(s, b).await;
    s.hub.send(Recipient::Staff, "booking.updated", json!({ "booking_id": b.id }));
}

/// After the work on a booking sent with deposit_mode percent: the 잔금 card in the customer chat (system line
/// `balance_due`, paid through the balance checkout) and the same request as a notice, AlimTalk or SMS. Nothing for a
/// booking paid in full. Best effort: a failure never undoes the completion.
pub(crate) async fn request_balance(s: &AppState, b: &BookingRow) {
    let balance = b.split_balance();
    if balance <= 0 {
        return;
    }
    if let Some(t) = b.thread_id {
        best_effort("chat", chat::post_system(s, t, "balance_due", json!({ "booking_id": b.id, "amount": balance }))).await;
    }
    let body = format!("{}원 잔금을 앱 채팅에서 결제해 주세요", won_text(balance));
    best_effort(
        "notify",
        notify(
            s,
            Recipient::User(b.user_id),
            "booking.balance_due",
            "잔금 결제 안내",
            &body,
            json!({ "booking_id": b.id, "amount": balance }),
        ),
    )
    .await;
}

/// Chat line and staff notice once the 잔금 of a booking sent with deposit_mode percent is paid.
pub(crate) async fn after_balance(s: &AppState, b: &BookingRow, amount: i64) {
    if !b.split_pay() {
        return;
    }
    if let Some(t) = b.thread_id {
        best_effort("chat", chat::post_system(s, t, "balance_paid", json!({ "amount": amount }))).await;
    }
    s.hub.send(Recipient::Staff, "booking.updated", json!({ "booking_id": b.id }));
}

/// 1234567 -> "1,234,567".
fn won_text(n: i64) -> String {
    let digits = n.unsigned_abs().to_string();
    let mut out = String::new();
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(c);
    }
    if n < 0 { format!("-{out}") } else { out }
}

/// Cancels each booking in `ids` the way a staff cancel does (refund of anything paid, coupon back, quotes closed,
/// notifications), with `why` as the chat line. A booking that changed since it was picked is skipped.
async fn cancel_each(s: &AppState, ids: Vec<Uuid>, why: &SystemCancel) -> usize {
    let mut done = 0;
    for id in ids {
        let outcome = match load_booking(&s.db, id).await {
            Ok(b) => apply_cancel_as(s, &b, None, SYSTEM, Some(why)).await.map(|()| b),
            Err(e) => Err(e),
        };
        match outcome {
            Ok(b) => {
                done += 1;
                tracing::info!(booking_id = %id, reason = why.code, "booking cancelled by the system");
                // A priced request held a seat: offer it to the waitlist like a customer cancel does.
                if b.final_price.is_some() {
                    best_effort("waitlist offer", super::waitlist::offer_for_slot(s, b.visit_date, b.start_hour as u8)).await;
                }
            }
            Err(ApiError::Conflict(_)) => {}
            Err(e) => tracing::warn!(booking_id = %id, error = %e, reason = why.code, "system cancel failed; next pass retries"),
        }
    }
    done
}

/// Lapsed for cancel: the deadline has passed, or (V1 rows only) the visit has started. A pre-V1 row whose visit has
/// started is left to its deadline, which 9003 clears when that visit is already past.
fn cancel_due() -> String {
    format!("(COALESCE(pay_due_at <= now(), FALSE) OR (NOT pre_v1 AND {VISIT_START} <= now()))")
}

/// Unpaid payment requests past `pay_due_at` (or, on V1 rows, their visit start): cancelled, coupon given back, seat freed.
/// Pre-V1 rows (`pre_v1`, migration 9003) are cancelled by their deadline only.
pub async fn expire_payment_requests(s: &AppState) -> ApiResult<usize> {
    let hours = request_hours(s).await?;
    // A V1 price sent without a deadline (by an older release during a rollback) gets one now, instead of staying
    // payable and holding its seat forever. A pre-V1 request whose visit is past keeps no deadline (9003).
    sqlx::query(&format!(
        "UPDATE bookings SET pay_due_at = LEAST(now() + make_interval(hours => $1), {VISIT_START})
          WHERE status = 0 AND final_price IS NOT NULL AND pay_due_at IS NULL AND (NOT pre_v1 OR {VISIT_START} > now())"
    ))
    .bind(i32::try_from(hours).map_err(|_| ApiError::Internal("payment_request_hours out of range".into()))?)
    .execute(&s.db)
    .await?;
    let lapsed = format!("final_price IS NOT NULL AND {}", cancel_due());
    let ids: Vec<Uuid> = sqlx::query_scalar(&format!("SELECT id FROM bookings WHERE status = 0 AND {lapsed} ORDER BY pay_due_at LIMIT $1"))
        .bind(BATCH)
        .fetch_all(&s.db)
        .await?;
    let why = SystemCancel {
        code: "pay_request_expired",
        params: json!({ "hours": hours }),
        still: lapsed,
    };
    Ok(cancel_each(s, ids, &why).await)
}

/// V1 requests staff never priced, once their wished date has passed (from the next KST day): closed.
pub async fn close_stale_requests(s: &AppState) -> ApiResult<usize> {
    let ids: Vec<Uuid> = sqlx::query_scalar(&format!(
        "SELECT id FROM bookings WHERE status = 0 AND final_price IS NULL AND NOT pre_v1 AND visit_date < {KST_TODAY} ORDER BY visit_date LIMIT $1"
    ))
    .bind(BATCH)
    .fetch_all(&s.db)
    .await?;
    let why = SystemCancel {
        code: "request_expired",
        params: json!({}),
        still: format!("final_price IS NULL AND NOT pre_v1 AND visit_date < {KST_TODAY}"),
    };
    Ok(cancel_each(s, ids, &why).await)
}

/// Paid visits with no partner on them, from the day after the visit date: completed (owner setting
/// `auto_complete_visits`). A visit that did not happen must be cancelled before then. A partner's job completes
/// through the partner app (photos and settlement) and is left alone. Only bookings paid through a payment request
/// (`pay_due_at` set) and paid in full qualify, or sent with deposit_mode percent (their 잔금 request goes out on
/// completion): older bookings, and an older deposit-only quote, stay with staff.
pub async fn auto_complete_visits(s: &AppState) -> ApiResult<usize> {
    if !settings_registry::get_flag(&s.db, &s.config, "auto_complete_visits").await? {
        return Ok(0);
    }
    let due = format!(
        "status IN (1, 2) AND pro_id IS NULL AND pay_due_at IS NOT NULL AND visit_date < {KST_TODAY} AND (balance_paid OR paid_amount + discount >= final_price OR deposit_percent IS NOT NULL)"
    );
    let ids: Vec<Uuid> = sqlx::query_scalar(&format!("SELECT id FROM bookings WHERE {due} ORDER BY visit_date LIMIT $1"))
        .bind(BATCH)
        .fetch_all(&s.db)
        .await?;
    let mut done = 0;
    for id in ids {
        let mut tx = s.db.begin().await?;
        let from: Option<i16> = sqlx::query_scalar(&format!("SELECT status FROM bookings WHERE id = $1 AND {due} FOR UPDATE"))
            .bind(id)
            .fetch_optional(&mut *tx)
            .await?;
        let Some(from) = from else {
            continue;
        };
        sqlx::query("UPDATE bookings SET status = 3, completed_at = now(), updated_at = now() WHERE id = $1")
            .bind(id)
            .execute(&mut *tx)
            .await?;
        audit(
            &mut *tx,
            "system",
            None,
            "booking.status",
            &id.to_string(),
            json!({ "from": from, "to": 3, "auto": true }),
        )
        .await?;
        tx.commit().await?;
        done += 1;
        tracing::info!(booking_id = %id, "visit completed the day after");
        finish_visit(s, &load_booking(&s.db, id).await?).await;
    }
    Ok(done)
}

/// One pass of every rule. Each rule's failure is logged and does not stop the others.
pub async fn pass(s: &AppState) -> ApiResult<usize> {
    let mut done = 0;
    for (rule, result) in [
        ("expire", expire_payment_requests(s).await),
        ("close", close_stale_requests(s).await),
        ("complete", auto_complete_visits(s).await),
    ] {
        match result {
            Ok(n) => done += n,
            Err(e) => tracing::warn!(rule, error = %e, "booking lifecycle rule failed; next pass retries"),
        }
    }
    Ok(done)
}

/// Starts the minute pass. Errors are logged and the loop goes on.
pub fn spawn(state: AppState) -> JoinHandle<()> {
    let mut stop = state.hub.drain_signal();
    tokio::spawn(async move {
        let mut tick = tokio::time::interval(PASS_EVERY);
        while crate::lifecycle::next_tick(&mut tick, &mut stop).await {
            crate::jobs::run(&state, "booking_lifecycle", pass(&state)).await;
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_deposit_is_the_share_rounded_to_100_won_at_least_100_and_never_above_the_price() {
        assert_eq!(deposit_for(Won(300_000), 10), Won(30_000));
        assert_eq!(deposit_for(Won(305_000), 10), Won(30_500));
        assert_eq!(deposit_for(Won(30_500), 10), Won(3_100));
        assert_eq!(deposit_for(Won(12_300), 1), Won(100));
        assert_eq!(deposit_for(Won(4_000), 1), Won(100));
        assert_eq!(deposit_for(Won(50), 1), Won(50));
        assert_eq!(deposit_for(Won(10_000), 100), Won(10_000));
    }

    #[test]
    fn a_coupon_comes_off_the_balance_first() {
        assert_eq!(deposit_after_coupon(300_000, 10, 20_000), 30_000);
        assert_eq!(deposit_after_coupon(300_000, 10, 280_000), 20_000);
        assert_eq!(deposit_after_coupon(300_000, 10, 400_000), 0);
    }

    #[test]
    fn won_text_groups_thousands() {
        assert_eq!(won_text(270_000), "270,000");
        assert_eq!(won_text(1_234_567), "1,234,567");
        assert_eq!(won_text(100), "100");
    }
}
