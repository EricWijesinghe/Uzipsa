// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

//! Console: bookings, status changes, quote desk, inboxes, dashboard.

use super::{
    audit,
    booking_core::lock_slot,
    bookings::{Actor, BOOKING_COLS, BookingRow, MAX_NOTE, apply_cancel, load_booking},
    catalog::load_formula,
    chat::{self, MessageRow, THREAD_COLS, ThreadRow},
    consult, dashboard_home, finance, growth,
};
use crate::{
    auth::{Role, Staff, live_staff_role},
    contract::{cursor_part, decode_cursor, encode_cursor, page_limit, paged},
    error::{ApiError, ApiResult},
    ops,
    realtime::{Recipient, notify},
    state::AppState,
};
use axum::{
    Json, Router,
    extract::{Path, Query, State},
    response::Response,
    routing::{get, post},
};
use chrono::{DateTime, NaiveDate, Utc};
use domain::{Won, booking::BookingStatus};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use uuid::Uuid;

const LIST_LIMIT: i64 = 200;

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/dashboard", get(dashboard))
        .route("/bookings", get(list_bookings))
        .route("/bookings/{id}", get(booking_detail))
        .route("/bookings/{id}/status", post(change_status))
        .route("/bookings/{id}/cancel", crate::idempotency::replayable(post(cancel)))
        .route("/bookings/{id}/quotes", get(quotes_for))
        .route("/bookings/{id}/send-quote", post(send_quote))
        .route("/bookings/{id}/resend-quote", post(resend_quote))
        .route("/threads", get(inbox))
        .route("/threads/{id}/messages", get(chat::messages).post(chat::send))
        .route("/threads/{id}/read", post(chat::mark_read))
}

#[derive(Serialize)]
struct Dashboard {
    today_jobs: i64,
    open_quotes: i64,
    unassigned: i64,
    unread_threads: i64,
    revenue_30d: i64,
    bookings_30d: i64,
    by_service: Value,
    /// Growth tiles: visible-review average (null without reviews) and referral funnel.
    average_rating: Option<f64>,
    referrals_invited: i64,
    referrals_rewarded: i64,
    /// Booking flow: time to assign, unassigned backlog and no-show rate per service (last 30 days). Null if unreadable.
    flow: Option<ops::FlowMetrics>,
    /// The screen signing in opens (운영 규칙): `dashboard`, or `inbox` as design v1.9 had it.
    console_home: String,
    /// `?view=home` only: the console home (dashboard_home.rs).
    #[serde(skip_serializing_if = "Option::is_none")]
    home: Option<Value>,
}

#[derive(Deserialize)]
struct DashboardQuery {
    view: Option<String>,
}

async fn dashboard(State(s): State<AppState>, Staff(st): Staff, Query(q): Query<DashboardQuery>) -> ApiResult<Json<Dashboard>> {
    let row: (i64, i64, i64, i64, i64) = sqlx::query_as(
        "SELECT
           (SELECT count(*) FROM bookings WHERE visit_date = (now() AT TIME ZONE 'Asia/Seoul')::date AND status BETWEEN 1 AND 3),
           (SELECT count(*) FROM bookings WHERE status = 0),
           (SELECT count(*) FROM bookings WHERE status = 1 AND pro_id IS NULL AND team_name IS NULL),
           (SELECT count(*) FROM chat_threads WHERE unread_staff > 0),
           (SELECT count(*) FROM bookings WHERE created_at > now() - interval '30 days')",
    )
    .fetch_one(&s.db)
    .await?;
    let by_service: Value = sqlx::query_scalar(
        "SELECT COALESCE(jsonb_object_agg(service_code, n), '{}'::jsonb) FROM (SELECT service_code, count(*) n FROM bookings WHERE created_at > now() - interval '30 days' GROUP BY 1) x",
    )
    .fetch_one(&s.db)
    .await?;
    let growth = growth::dashboard_figures(&s.db).await?;
    Ok(Json(Dashboard {
        today_jobs: row.0,
        open_quotes: row.1,
        unassigned: row.2,
        unread_threads: row.3,
        revenue_30d: finance::net_revenue_30d(&s.db).await?,
        bookings_30d: row.4,
        by_service,
        average_rating: growth.average_rating,
        referrals_invited: growth.invited,
        referrals_rewarded: growth.rewarded,
        flow: ops::flow_status(&s.db).await,
        console_home: crate::settings_registry::get_text(&s.db, &s.config, "console_home").await?,
        home: if q.view.as_deref() == Some("home") {
            Some(dashboard_home::view(&s, st).await?)
        } else {
            None
        },
    }))
}

#[derive(Deserialize)]
struct BookingFilter {
    status: Option<i16>,
    service: Option<String>,
    from: Option<NaiveDate>,
    to: Option<NaiveDate>,
    q: Option<String>,
    /// Consult-first stage: `consult` (no price yet), `requested` (priced, unpaid), `paid` (to be visited)
    /// or `visits` (paid or done: the console's paid-visits calendar).
    stage: Option<String>,
    limit: Option<i64>,
    cursor: Option<String>,
}

/// SQL condition for a [`BookingFilter::stage`]; unknown names are a bad request.
fn stage_sql(stage: Option<&str>) -> ApiResult<&'static str> {
    Ok(match stage {
        None => "TRUE",
        Some("consult") => "b.status = 0 AND b.final_price IS NULL",
        Some("requested") => "b.status = 0 AND b.final_price IS NOT NULL",
        Some("paid") => "b.status IN (1, 2)",
        Some("visits") => "b.status IN (1, 2, 3)",
        Some(_) => return Err(ApiError::BadRequest("invalid_stage")),
    })
}

/// Earliest visit first; keyset cursor over (visit_date, start_hour, id).
async fn list_bookings(State(s): State<AppState>, _st: Staff, Query(f): Query<BookingFilter>) -> ApiResult<Response> {
    let limit = page_limit(f.limit)?;
    let stage = stage_sql(f.stage.as_deref())?;
    let (date, hour, id) = match decode_cursor(f.cursor.as_deref(), 3)? {
        Some(p) => (
            Some(cursor_part::<NaiveDate>(&p[0])?),
            Some(cursor_part::<i16>(&p[1])?),
            Some(cursor_part::<Uuid>(&p[2])?),
        ),
        None => (None, None, None),
    };
    let q = f.q.map(|q| format!("%{}%", q.replace(['%', '_'], "")));
    let rows: Vec<BookingRow> = sqlx::query_as(&format!(
        "SELECT {BOOKING_COLS} FROM bookings b LEFT JOIN users u ON u.id = b.user_id
         WHERE ($1::smallint IS NULL OR b.status = $1) AND ($2::text IS NULL OR b.service_code = $2)
           AND ($3::date IS NULL OR b.visit_date >= $3) AND ($4::date IS NULL OR b.visit_date <= $4)
           AND ($5::text IS NULL OR b.number ILIKE $5 OR u.phone LIKE $5 OR u.name ILIKE $5 OR b.address->>'road_address' ILIKE $5)
           AND ($7::date IS NULL OR b.visit_date > $7 OR (b.visit_date = $7 AND (b.start_hour > $8 OR (b.start_hour = $8 AND b.id > $9))))
           AND {stage}
         ORDER BY b.visit_date, b.start_hour, b.id LIMIT $6"
    ))
    .bind(f.status)
    .bind(f.service)
    .bind(f.from)
    .bind(f.to)
    .bind(q)
    .bind(limit)
    .bind(date)
    .bind(hour)
    .bind(id)
    .fetch_all(&s.db)
    .await?;
    Ok(paged(rows, limit, |r| {
        encode_cursor(&[&r.visit_date.to_string(), &r.start_hour.to_string(), &r.id.to_string()])
    }))
}

#[derive(Serialize)]
struct BookingDetail {
    booking: BookingRow,
    customer: Value,
    payments: Value,
    estimate_breakdown: Option<Value>,
}

async fn booking_detail(State(s): State<AppState>, Staff(st): Staff, Path(id): Path<Uuid>) -> ApiResult<Json<BookingDetail>> {
    // PIPA 제29조 안전조치: every staff read of a customer's contact details leaves a record.
    audit(
        &s.db,
        "staff",
        Some(st.id),
        "customer.pii_view",
        &id.to_string(),
        json!({ "fields": ["phone", "email"] }),
    )
    .await?;
    let booking = load_booking(&s.db, id).await?;
    let customer: Value = sqlx::query_scalar("SELECT jsonb_build_object('id', id, 'name', name, 'phone', phone, 'email', email) FROM users WHERE id = $1")
        .bind(booking.user_id)
        .fetch_one(&s.db)
        .await?;
    let payments: Value = sqlx::query_scalar(
        "SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'amount', amount, 'kind', kind, 'status', status, 'refunded', refunded_amount, 'at', created_at) ORDER BY created_at), '[]'::jsonb) FROM payments WHERE booking_id = $1",
    )
    .bind(id)
    .fetch_one(&s.db)
    .await?;
    let answers = booking
        .answers
        .clone()
        .and_then(|a| serde_json::from_value::<domain::quote::QuoteAnswers>(a).ok());
    let estimate_breakdown = match answers {
        Some(a) => {
            let lines = super::catalog::addon_lines(&s.db, &a).await?;
            // The booking was priced with its slot's peak surcharge; the breakdown must show the same peak.
            let peak_bps = super::catalog::slot_peak_bps(&s.db, booking.visit_date, booking.start_hour).await?;
            Some(serde_json::to_value(load_formula(&s.db).await?.estimate_with_addons(&a, peak_bps, &lines)?).unwrap_or(Value::Null))
        }
        None => None,
    };
    Ok(Json(BookingDetail {
        booking,
        customer,
        payments,
        estimate_breakdown,
    }))
}

#[derive(Deserialize)]
struct StatusChange {
    status: i16,
    team_name: Option<String>,
}

async fn change_status(State(s): State<AppState>, Staff(st): Staff, Path(id): Path<Uuid>, Json(c): Json<StatusChange>) -> ApiResult<Json<BookingRow>> {
    let b = load_booking(&s.db, id).await?;
    let to = BookingStatus::from_i16(c.status).ok_or(ApiError::BadRequest("invalid_status"))?;
    if to == BookingStatus::Cancelled {
        return Err(ApiError::BadRequest("use_cancel"));
    }
    // Without a partner, staff close a paid visit straight from confirmed (team assignment happens outside the system).
    let desk_done = b.status()? == BookingStatus::Confirmed && to == BookingStatus::Completed && b.pro_id.is_none();
    if !desk_done {
        b.status()?.transition(to)?;
    }
    // Deposit confirms quote bookings, and a pro's job completes through the
    // completion check (photos + settlement); staff can't shortcut either.
    if b.status()? == BookingStatus::Consultation {
        return Err(ApiError::Conflict("deposit_required"));
    }
    if to == BookingStatus::Completed && b.pro_id.is_some() {
        return Err(ApiError::Conflict("pro_completes_job"));
    }
    if to == BookingStatus::TeamAssigned && b.pro_id.is_none() && c.team_name.as_deref().is_none_or(|t| t.trim().is_empty()) {
        return Err(ApiError::BadRequest("team_required"));
    }
    let moved = sqlx::query(
        "UPDATE bookings SET status = $3,
           team_name = CASE WHEN $3 = 1 THEN NULL ELSE COALESCE($4, team_name) END,
           pro_id = CASE WHEN $3 = 1 THEN NULL ELSE pro_id END,
           assignee_id = CASE WHEN $3 = 1 THEN NULL ELSE assignee_id END,
           completed_at = CASE WHEN $3 = 3 THEN now() ELSE completed_at END, updated_at = now()
         WHERE id = $1 AND status = $2",
    )
    .bind(id)
    .bind(b.status)
    .bind(c.status)
    .bind(c.team_name.map(|t| t.trim().to_string()))
    .execute(&s.db)
    .await?;
    if moved.rows_affected() == 0 {
        return Err(ApiError::Conflict("booking_changed"));
    }
    audit(
        &s.db,
        "staff",
        Some(st.id),
        "booking.status",
        &id.to_string(),
        json!({ "from": b.status, "to": c.status }),
    )
    .await?;
    if to == BookingStatus::Completed {
        // Rewards, the chat line and the review request, the same as the next-day completion.
        let done = load_booking(&s.db, id).await?;
        consult::finish_visit(&s, &done).await;
        return Ok(Json(done));
    }
    if let Some(t) = b.thread_id {
        // The status is committed: a chat hiccup must not turn it into a 5xx.
        crate::util::best_effort("chat", chat::post_system(&s, t, "status_changed", json!({ "status": c.status }))).await;
    }
    notify(
        &s,
        Recipient::User(b.user_id),
        "booking.status",
        "예약 상태가 바뀌었어요",
        &b.number,
        json!({ "booking_id": id, "status": c.status }),
    )
    .await?;
    Ok(Json(load_booking(&s.db, id).await?))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CancelRequest {
    /// None = full refund; otherwise refund at most this amount (late-cancel fee).
    refund_amount: Option<i64>,
}

/// Staff cancel with a refund. Live role, not the token: a deactivated account's token lives on for its TTL.
/// Consultants may refund too: the refund never exceeds what the customer paid on a booking that is still open.
async fn cancel(State(s): State<AppState>, Staff(st): Staff, Path(id): Path<Uuid>, Json(c): Json<CancelRequest>) -> ApiResult<Json<BookingRow>> {
    live_staff_role(&s.db, st.id).await?;
    let b = load_booking(&s.db, id).await?;
    b.status()?.transition(BookingStatus::Cancelled)?;
    if c.refund_amount.is_some_and(|a| a < 0) {
        return Err(ApiError::BadRequest("invalid_amount"));
    }
    apply_cancel(
        &s,
        &b,
        c.refund_amount,
        Actor {
            role: "staff",
            id: Some(st.id),
        },
    )
    .await?;
    audit(
        &s.db,
        "staff",
        Some(st.id),
        "booking.cancel",
        &id.to_string(),
        json!({ "refund_amount": c.refund_amount }),
    )
    .await?;
    Ok(Json(load_booking(&s.db, id).await?))
}

#[derive(Serialize, sqlx::FromRow)]
struct QuoteRow {
    id: Uuid,
    pro_id: Uuid,
    pro_name: String,
    team_name: String,
    rating: Option<f64>,
    amount: i64,
    note: String,
    state: String,
}

async fn quotes_for(State(s): State<AppState>, _st: Staff, Path(id): Path<Uuid>) -> ApiResult<Json<Vec<QuoteRow>>> {
    let rows = sqlx::query_as(
        "SELECT q.id, q.pro_id, p.name AS pro_name, p.team_name, (SELECT avg(rating)::float8 FROM reviews r WHERE r.pro_id = p.id AND NOT r.hidden) AS rating, q.amount, q.note, q.state
         FROM quotes q JOIN pros p ON p.id = q.pro_id WHERE q.booking_id = $1 AND q.state <> 'withdrawn' ORDER BY q.amount",
    )
    .bind(id)
    .fetch_all(&s.db)
    .await?;
    Ok(Json(rows))
}

#[derive(Deserialize)]
struct SendQuote {
    final_price: i64,
    /// Pro quote this price comes from; that pro is attached when the deposit is paid.
    quote_id: Option<Uuid>,
    note: Option<String>,
    /// The visit slot agreed in the consultation, both or neither; absent keeps the requested slot.
    #[serde(default)]
    visit_date: Option<NaiveDate>,
    #[serde(default)]
    start_hour: Option<u8>,
    /// Admin only: send a price outside [`QUOTE_RATIO_MIN_PCT`, `QUOTE_RATIO_MAX_PCT`] of the estimate.
    #[serde(default, rename = "override")]
    override_ratio: bool,
}

const MIN_QUOTE_PRICE: i64 = 10_000;
const MAX_QUOTE_PRICE: i64 = 50_000_000;
/// A final price below 30% or above 300% of the estimate is almost always a typo.
const QUOTE_RATIO_MIN_PCT: i64 = 30;
const QUOTE_RATIO_MAX_PCT: i64 = 300;

/// Checks the rounded price and its deposit. `override_ok` lifts only the estimate-ratio guard.
fn check_quote_price(price: Won, deposit: Won, estimate: Option<i64>, override_ok: bool) -> ApiResult<()> {
    if !(MIN_QUOTE_PRICE..=MAX_QUOTE_PRICE).contains(&price.0) || deposit.0 <= 0 {
        return Err(ApiError::BadRequest("invalid_amount"));
    }
    let out_of_ratio = estimate
        .filter(|e| *e > 0)
        .is_some_and(|e| price.0 * 100 < e * QUOTE_RATIO_MIN_PCT || price.0 * 100 > e * QUOTE_RATIO_MAX_PCT);
    if out_of_ratio && !override_ok {
        return Err(ApiError::Conflict("quote_override_required"));
    }
    Ok(())
}

async fn send_quote(State(s): State<AppState>, Staff(st): Staff, Path(id): Path<Uuid>, Json(q): Json<SendQuote>) -> ApiResult<Json<MessageRow>> {
    // Role and active flag from the staff row, not the token: a demoted or deactivated account's token lives on.
    let role = live_staff_role(&s.db, st.id).await?;
    if q.override_ratio && role != Role::StaffAdmin {
        return Err(ApiError::Forbidden);
    }
    if q.note.as_ref().is_some_and(|n| n.chars().count() > MAX_NOTE) {
        return Err(ApiError::BadRequest("note_too_long"));
    }
    let b = load_booking(&s.db, id).await?;
    if b.status()? != BookingStatus::Consultation {
        return Err(ApiError::Conflict("not_open_quote"));
    }
    let on = consult::enabled(&s).await?;
    // Pay-now: staff never put a first price on a quote service. A request priced before the switch went off keeps
    // its flow (new price or resend), so a customer already shown a payment card is not stranded.
    let quote: bool = sqlx::query_scalar("SELECT EXISTS (SELECT 1 FROM services WHERE code = $1 AND pricing->>'type' = 'quote')")
        .bind(&b.service_code)
        .fetch_one(&s.db)
        .await?;
    if !on && b.final_price.is_none() && quote {
        return Err(ApiError::Conflict("quote_not_bookable"));
    }
    // A request without answers was opened while consult-first was on: it keeps that flow after the switch goes off.
    let consult_first = on || b.answers.is_none();
    // Bounded before rounding so the arithmetic below cannot overflow.
    if !(1..=MAX_QUOTE_PRICE).contains(&q.final_price) {
        return Err(ApiError::BadRequest("invalid_amount"));
    }
    let price = Won(q.final_price).round100();
    // Consult-first: the customer pays the whole price at once, so the amount due is the price (less a coupon later);
    // with deposit_mode percent only that share now and the 잔금 after the work.
    let percent = if consult_first { consult::deposit_percent(&s).await? } else { None };
    let deposit = match (consult_first, percent) {
        (false, _) => load_formula(&s.db).await?.deposit(price),
        (true, None) => price,
        (true, Some(p)) => consult::deposit_for(price, p),
    };
    check_quote_price(price, deposit, b.estimate, q.override_ratio)?;
    let (visit_date, start_hour) = consult::request_slot(&s, &b, q.visit_date, q.start_hour, consult_first).await?;
    let hours = consult::request_hours(&s).await?;
    let mut tx = s.db.begin().await?;
    // Slot lock first, then the row (as a reschedule does): the request holds its seat from now until paid or expired,
    // so every send checks the slot's capacity, moved or not. Its own earlier send does not count.
    lock_slot(&mut tx, visit_date, start_hour, Some(id)).await?;
    // A new price voids the coupon put on the old one, and restarts the payment window. The window never runs past
    // the visit start: a cleaning cannot be paid for once it should have begun.
    let pay_due_at: Option<DateTime<Utc>> = sqlx::query_scalar(
        "UPDATE bookings SET final_price = $2, deposit = $3, visit_date = $4, start_hour = $5, coupon_id = NULL, discount = 0,
           pay_due_at = LEAST(now() + make_interval(hours => $6), ($4::date + make_interval(hours => $5::int)) AT TIME ZONE 'Asia/Seoul'),
           deposit_percent = $7, updated_at = now()
         WHERE id = $1 AND status = 0 RETURNING pay_due_at",
    )
    .bind(id)
    .bind(price.0)
    .bind(deposit.0)
    .bind(visit_date)
    .bind(i16::from(start_hour))
    .bind(i32::try_from(hours).map_err(|_| ApiError::Internal("payment_request_hours out of range".into()))?)
    .bind(percent.map(|p| i16::try_from(p).unwrap_or(100)))
    .fetch_optional(&mut *tx)
    .await?;
    // Paid or cancelled since the read above: no quote changes and no card.
    let Some(pay_due_at) = pay_due_at else {
        return Err(ApiError::Conflict("not_open_quote"));
    };
    sqlx::query("UPDATE coupons SET used_booking_id = NULL WHERE used_booking_id = $1")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    sqlx::query("UPDATE quotes SET state = 'waiting', updated_at = now() WHERE booking_id = $1 AND state = 'selected'")
        .bind(id)
        .execute(&mut *tx)
        .await?;
    if let Some(qid) = q.quote_id {
        let r = sqlx::query("UPDATE quotes SET state = 'selected', updated_at = now() WHERE id = $1 AND booking_id = $2 AND state = 'waiting'")
            .bind(qid)
            .bind(id)
            .execute(&mut *tx)
            .await?;
        if r.rows_affected() == 0 {
            return Err(ApiError::Conflict("quote_unavailable"));
        }
    }
    let thread = chat::booking_thread(&mut tx, "customer", b.user_id, id, &b.service_code).await?;
    let msg = chat::insert_message(
        &mut tx,
        thread,
        "staff",
        Some(st.id),
        "quote",
        // Card rows come from the booking row, never from the request: what the customer sees is what is booked.
        json!({
            "booking_id": id, "final_price": price.0, "deposit": deposit.0, "balance": price.0 - deposit.0, "note": q.note,
            "service_code": b.service_code, "visit_date": visit_date, "start_hour": start_hour,
            "estimate": b.estimate, "answers": b.answers, "pay_due_at": pay_due_at, "full": deposit == price,
        }),
    )
    .await?;
    tx.commit().await?;
    chat::broadcast_message(&s, &msg).await?;
    audit(
        &s.db,
        "staff",
        Some(st.id),
        "quote.send",
        &id.to_string(),
        json!({ "final_price": price.0, "quote_id": q.quote_id, "override": q.override_ratio, "visit_date": visit_date, "start_hour": start_hour }),
    )
    .await?;
    Ok(Json(msg))
}

/// Re-sends the booking's last quote card to the customer, byte for byte: the price, deposit and
/// estimate are not recomputed, so the desk cannot change the amount through this action.
async fn resend_quote(State(s): State<AppState>, Staff(st): Staff, Path(id): Path<Uuid>) -> ApiResult<Json<MessageRow>> {
    let b = load_booking(&s.db, id).await?;
    if b.status()? != BookingStatus::Consultation {
        return Err(ApiError::Conflict("not_open_quote"));
    }
    // The same card keeps its deadline: once past, a new price must be sent.
    if b.pay_due_at.is_some_and(|d| d <= Utc::now()) {
        return Err(ApiError::Conflict("payment_request_expired"));
    }
    let mut tx = s.db.begin().await?;
    let thread = chat::booking_thread(&mut tx, "customer", b.user_id, id, &b.service_code).await?;
    let last: Option<Value> =
        sqlx::query_scalar("SELECT body FROM chat_messages WHERE thread_id = $1 AND kind = 'quote' ORDER BY created_at DESC, id DESC LIMIT 1")
            .bind(thread)
            .fetch_optional(&mut *tx)
            .await?;
    let body = last.ok_or(ApiError::Conflict("no_quote_sent"))?;
    let msg = chat::insert_message(&mut tx, thread, "staff", Some(st.id), "quote", body.clone()).await?;
    tx.commit().await?;
    chat::broadcast_message(&s, &msg).await?;
    audit(
        &s.db,
        "staff",
        Some(st.id),
        "quote.resend",
        &id.to_string(),
        json!({ "message_id": msg.id, "final_price": body["final_price"] }),
    )
    .await?;
    Ok(Json(msg))
}

#[derive(Deserialize)]
struct InboxQuery {
    audience: Option<String>,
}

/// Staff inbox row: the thread plus the customer's name and phone (empty for partner threads).
#[derive(Serialize, sqlx::FromRow)]
struct InboxRow {
    #[serde(flatten)]
    #[sqlx(flatten)]
    thread: ThreadRow,
    customer_name: Option<String>,
    customer_phone: Option<String>,
}

async fn inbox(State(s): State<AppState>, _st: Staff, Query(q): Query<InboxQuery>) -> ApiResult<Json<Vec<InboxRow>>> {
    let aud = q.audience.unwrap_or_else(|| "customer".into());
    if aud != "customer" && aud != "partner" {
        return Err(ApiError::BadRequest("invalid_audience"));
    }
    let rows = sqlx::query_as(&format!(
        "SELECT {THREAD_COLS}, u.name AS customer_name, u.phone AS customer_phone FROM chat_threads t
           LEFT JOIN users u ON u.id = t.user_id
          WHERE t.audience = $1 ORDER BY (t.unread_staff > 0) DESC, t.last_message_at DESC LIMIT $2"
    ))
    .bind(aud)
    .bind(LIST_LIMIT)
    .fetch_all(&s.db)
    .await?;
    Ok(Json(rows))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quote_price_bounds_and_ratio_guard() {
        let ok = |p: i64, e: Option<i64>, o: bool| check_quote_price(Won(p), Won(p / 10), e, o).is_ok();
        assert!(ok(350_000, Some(346_500), false));
        assert!(!ok(0, None, false), "zero");
        assert!(!ok(9_900, None, false), "below the minimum");
        assert!(!ok(MAX_QUOTE_PRICE + 100, None, false), "over the maximum");
        assert!(check_quote_price(Won(10_000), Won(0), None, false).is_err(), "zero deposit");
        assert!(!ok(1_050_000, Some(346_500), false), "over 3x needs override");
        assert!(ok(1_050_000, Some(346_500), true));
        assert!(!ok(100_000, Some(346_500), false), "under 0.3x needs override");
        assert!(ok(103_950, Some(346_500), false), "exactly 0.3x is fine");
        assert!(ok(1_039_500, Some(346_500), false), "exactly 3x is fine");
        assert!(ok(20_000, None, false), "no estimate, no ratio guard");
    }
}
