// Field flow (M3.4): the team leader's 방문 안내, 추가금, 잔금 request, before/after photos, 검수 사인 and daily settle, and
// the console's view of the same. Every call answers 404 while the server's feature.team_app is off.
// Console calls marked "step-up" may answer 403 `stepup_required`: wrap them in `withStepUp` (auth.ts).

import type { Api } from './client';
import { call } from './http';

const id = encodeURIComponent;

export type PhotoSide = 'before' | 'after';
export type Collect = 'leader' | 'office';

export interface FieldSettlement {
  settle_kind: 'toss' | 'office_collected' | 'leader_collected';
  state: string;
  gross: number;
  fee: number;
  net: number;
  tip: number;
  collected: number;
  office_due: number;
  expense_amount: number;
  expense_note: string | null;
  settled_at: string | null;
  approved_at: string | null;
  in_payout: boolean;
}

/** A job's field state; photo and signature links come signed. */
export interface FieldState {
  photos: Record<PhotoSide, string[]>;
  photo_counts: Record<PhotoSide, number>;
  inspection: { photo: string; notice: string; signer_name: string | null; signed_at: string } | null;
  inspection_notice: string;
  extra_amount: number;
  extra_note: string | null;
  balance_requested_at: string | null;
  balance_collect: string | null;
  visit_guide_sent_at: string | null;
  settlement: FieldSettlement | null;
}

/** A text as it would go now; `phone` only while the leader may see the customer's number. */
export interface TextPreview {
  body: string;
  phone?: string | null;
  account?: { bank: string; account_last4: string; holder: string } | null;
  throttled_until: string | null;
}

export interface SettleRow extends FieldSettlement {
  booking_id: string;
  number: string;
  district_code: string;
  start_hour: number;
  price: number;
  extra_amount: number;
  extra_note: string | null;
  deposit: number | null;
  discount: number;
  paid_amount: number;
  owed: number;
  balance_collect: string | null;
}

export interface SettleTotals {
  collected: number;
  office_due: number;
  expense: number;
  payout: number;
}

export interface SettleDay {
  date: string;
  items: SettleRow[];
  totals: SettleTotals;
  approved: boolean;
}

export interface SettleItem {
  booking_id: string;
  collect: Collect;
  expense_amount?: number;
  expense_note?: string;
}

export interface LeaderDay {
  pro_id: string;
  name: string;
  items: SettleRow[];
  totals: SettleTotals;
  settled: number;
  approved: number;
}

const job = (bookingId: string) => `/v1/team/jobs/${id(bookingId)}`;

// ---- team leader ----
export const jobField = (api: Api, bookingId: string) => call<FieldState>(api, 'GET', `${job(bookingId)}/field`);
/** Adds uploaded photos (`uploadPhoto` urls) to one side; a resend adds nothing. */
export const addJobPhotos = (api: Api, bookingId: string, side: PhotoSide, photos: string[]) =>
  call<FieldState>(api, 'POST', `${job(bookingId)}/photos`, { body: { side, photos } });
/** `name` is the file name of a photo path (`/files/<name>`). */
export const removeJobPhoto = (api: Api, bookingId: string, name: string) =>
  call<FieldState>(api, 'DELETE', `${job(bookingId)}/photos/${id(name)}`);
export const signInspection = (api: Api, bookingId: string, photo: string, signerName?: string) =>
  call<FieldState>(api, 'PUT', `${job(bookingId)}/inspection`, {
    body: signerName ? { photo, signer_name: signerName } : { photo },
  });
export const setJobExtra = (api: Api, bookingId: string, amount: number, note: string) =>
  call<FieldState>(api, 'PUT', `${job(bookingId)}/extra`, { body: { amount, note } });
export const visitGuidePreview = (api: Api, bookingId: string) =>
  call<TextPreview>(api, 'GET', `${job(bookingId)}/visit-guide`);
/** `device`: the leader texted from their own phone; the server only logs it. */
export const sendVisitGuide = (api: Api, bookingId: string, via: 'server' | 'device') =>
  call<FieldState>(api, 'POST', `${job(bookingId)}/visit-guide`, { body: { via } });
export const balancePreview = (api: Api, bookingId: string) =>
  call<TextPreview>(api, 'GET', `${job(bookingId)}/balance-request`);
export const requestBalance = (api: Api, bookingId: string, collect: Collect) =>
  call<FieldState>(api, 'POST', `${job(bookingId)}/balance-request`, { body: { collect } });
export const settleDay = (api: Api, date: string) =>
  call<SettleDay>(api, 'GET', '/v1/team/settle', { query: { date } });
export const submitSettle = (api: Api, date: string, items: SettleItem[]) =>
  call<SettleDay>(api, 'POST', '/v1/team/settle', { body: { date, items } });

// ---- console ----
export const bookingField = (api: Api, bookingId: string) =>
  call<FieldState>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/field`);
/** Admin: corrects the leader's 추가금. */
export const correctExtra = (api: Api, bookingId: string, amount: number, note: string) =>
  call<FieldState>(api, 'PUT', `/v1/admin/bookings/${id(bookingId)}/extra`, { body: { amount, note } });
export const fieldSettles = (api: Api, date: string) =>
  call<{ date: string; leaders: LeaderDay[] }>(api, 'GET', '/v1/admin/field-settles', { query: { date } });
/** Admin + step-up: confirms (locks) a leader's settled day. */
export const approveFieldSettle = (api: Api, proId: string, date: string) =>
  call<{ ok: boolean; rows: number }>(api, 'POST', '/v1/admin/field-settles/approve', {
    body: { pro_id: proId, date },
  });
/** Admin + step-up: reopens a confirmed day that has not been paid out. */
export const undoFieldSettle = (api: Api, proId: string, date: string) =>
  call<{ ok: boolean; rows: number }>(api, 'POST', '/v1/admin/field-settles/undo', { body: { pro_id: proId, date } });
