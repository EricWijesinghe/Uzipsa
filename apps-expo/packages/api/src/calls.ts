// Console call desk (M4.1 server, M4.2 screens; feature.call_desk): off, every call answers 404. Staff read the live
// board, the call log, the numbers and the order attribution, and keep memos; keyphones and 050 numbers are set by an
// admin (a staff member sees only the keyphone of their own desk); the Centrex password is the developer's alone.

import type { Api } from './client';
import { call, download } from './http';
import type { Json } from './v1';

const id = encodeURIComponent;

export type CallStatus = 'ringing' | 'answered' | 'missed' | 'unknown';

/** Where a live call rang: the keyphone and the staff member at that desk. */
export interface CallRing {
  phone_id: number;
  /** Detail only. */
  staff_id?: string | null;
  label: string;
  number: string;
  staff_name: string | null;
  rang_at: string;
}

/** A call as the log and the board show it. */
export interface CallRow {
  id: number;
  /** Null when the number was withheld. */
  caller: string | null;
  virtual_number: string | null;
  brand_name: string | null;
  region_name: string | null;
  district: string | null;
  inflow_source_name: string | null;
  status: CallStatus;
  started_at: string;
  connected_at: string | null;
  ended_at?: string | null;
  in_duration_sec?: number | null;
  answered_by?: string | null;
  answered_by_name?: string | null;
  memo: string | null;
  memo_revision: number | null;
  /** Board only. */
  earlier_calls?: number;
  at_my_desk?: boolean;
  rings?: CallRing[];
}

export interface MemoRevision {
  revision: number;
  body: string;
  written_by: string | null;
  written_by_name: string | null;
  written_at: string;
}

export interface CallDetail extends CallRow {
  rings: CallRing[];
  memo_history: MemoRevision[];
}

export interface CallFilter {
  /** Three or more digits anywhere in the number. */
  caller?: string;
  /** Words in the memo. */
  q?: string;
  status?: CallStatus;
  from?: string;
  to?: string;
  /** Calls answered by me or rung on my desk. */
  mine?: boolean;
  /** Older than this call id (the next page). */
  before?: number;
}

/** Ringing or talking now, newest first. */
export const liveCalls = (api: Api) => call<{ items: CallRow[] }>(api, 'GET', '/v1/admin/calls/live');
/** Newest first, 100 a page; `next` is the `before` of the next page. */
export const callLog = (api: Api, filter: CallFilter = {}) =>
  call<{ items: CallRow[]; next: number | null }>(api, 'GET', '/v1/admin/calls', {
    query: { ...filter, mine: filter.mine ? 'true' : undefined },
  });
export const callDetail = (api: Api, callId: number) => call<CallDetail>(api, 'GET', `/v1/admin/calls/${callId}`);
/** `revision`: the one the text was started from (0: none). 409 `memo_changed` when someone saved in between. */
export const saveCallMemo = (api: Api, callId: number, body: string, revision: number) =>
  call<CallDetail>(api, 'PUT', `/v1/admin/calls/${callId}/memo`, { body: { body, revision } });
/** A person's fix of the brand or who answered (marked manual: a later CDR or ring keeps it). `answered_by` "" clears. */
export const fixCallAttribution = (api: Api, callId: number, body: { brand_id?: number; answered_by?: string }) =>
  call<CallDetail>(api, 'PUT', `/v1/admin/calls/${callId}/attribution`, { body });

/** One group's numbers (a desk, source, brand, 050 number or hour). */
export interface CallMeasures {
  id: string | number | null;
  name: string | null;
  received: number;
  answered: number;
  missed: number;
  answer_rate: number;
  avg_talk_sec: number;
  total_talk_sec: number;
  leads: number;
  booked: number;
  revenue: number;
}
export interface CallStatsResult {
  from: string;
  to: string;
  /** False while the CLEANUS bridge key is missing: no 예약 or 매출. */
  attribution: boolean;
  total: CallMeasures;
  by_staff: CallMeasures[];
  by_source: CallMeasures[];
  by_brand: CallMeasures[];
  by_number: CallMeasures[];
  by_hour: CallMeasures[];
}
/** Dates are KST `YYYY-MM-DD`, both included, at most 93 days apart. */
export const callStats = (api: Api, from: string, to: string) =>
  call<CallStatsResult>(api, 'GET', '/v1/admin/calls/stats', { query: { from, to } });
/** Step-up. The same numbers as CSV (no caller numbers). */
export const exportCallStats = (api: Api, from: string, to: string) =>
  download(api, 'GET', '/v1/admin/calls/stats/export', { query: { from, to } });

export interface AttributedOrder {
  uuid: string;
  status: string;
  ordered_at: string;
  scheduled_date: string | null;
  quote_amount: number | null;
  creator_name: string | null;
  canceled: boolean;
  first_call: {
    id: number;
    caller: string | null;
    started_at: string;
    brand_name: string | null;
    inflow_source_name: string | null;
    virtual_number: string | null;
    staff_name: string | null;
  } | null;
}
export const callAttribution = (api: Api, from: string, to: string) =>
  call<{ configured: boolean; matched: number; unmatched: number; items: AttributedOrder[] }>(
    api,
    'GET',
    '/v1/admin/calls/attribution',
    { query: { from, to } },
  );

// ---- keyphones and 050 numbers ----
export interface DeskPhone {
  id: number;
  number: string;
  exten: string | null;
  label: string;
  staff_id: string | null;
  staff_name: string | null;
  active: boolean;
  password_set: boolean;
}
/** Admins: every keyphone; staff: the one(s) of their own desk. */
export const deskPhones = (api: Api) => call<{ items: DeskPhone[] }>(api, 'GET', '/v1/admin/call-desk/phones');
/** `staff_id`: "" clears the desk. The callback token is shown this once. */
export const addDeskPhone = (
  api: Api,
  body: { number: string; exten?: string; label?: string; staff_id?: string; active?: boolean },
) => call<{ phone: DeskPhone; callback_token: string }>(api, 'POST', '/v1/admin/call-desk/phones', { body });
export const updateDeskPhone = (
  api: Api,
  phoneId: number,
  body: { exten?: string; label?: string; staff_id?: string; active?: boolean },
) => call<DeskPhone>(api, 'PUT', `/v1/admin/call-desk/phones/${phoneId}`, { body });
export const rotateDeskCallback = (api: Api, phoneId: number) =>
  call<{ callback_token: string }>(api, 'POST', `/v1/admin/call-desk/phones/${phoneId}/callback-token`);
/** Developer only, step-up. Write-only; "" clears it. */
export const setCentrexPassword = (api: Api, phoneId: number, password: string) =>
  call<DeskPhone>(api, 'PUT', `/v1/admin/call-desk/phones/${phoneId}/centrex-password`, { body: { password } });

export interface VirtualNumber {
  number: string;
  brand_id: number | null;
  region_code: string | null;
  district: string | null;
  inflow_source_id: number | null;
  memo: string;
  active: boolean;
  mapped: boolean;
}
export interface Named {
  id: number;
  name: string;
}
/** The 050 numbers and the choices for them (active brands, sources, regions). */
export const virtualNumbers = (api: Api) =>
  call<{ items: VirtualNumber[]; brands: Named[]; sources: Named[]; regions: { code: string; name: string }[] }>(
    api,
    'GET',
    '/v1/admin/call-desk/numbers',
  );
/** Admin. Creates or replaces the mapping; a field left out is cleared. */
export const putVirtualNumber = (
  api: Api,
  number: string,
  body: {
    brand_id: number | null;
    region_code: string | null;
    district: string | null;
    inflow_source_id: number | null;
    memo: string;
    active: boolean;
  },
) => call(api, 'PUT', `/v1/admin/call-desk/numbers/${id(number)}`, { body });
/** The Delphicom, Centrex and CLEANUS cards (same shape as the setup cards) and the addresses to give each vendor. */
export const callDeskCards = (api: Api) =>
  call<{ cards: Json[]; webhooks: Record<string, string> }>(api, 'GET', '/v1/admin/call-desk/cards');
