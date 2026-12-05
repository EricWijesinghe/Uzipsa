// Console calls for Version 1 (expo-port 02 §6): P0 front screens and the P1 operating screens.
// Calls marked "step-up" may answer 403 `stepup_required`: wrap them in `withStepUp` (auth.ts). Owner calls need
// admin + is_owner first (403 `forbidden`, no prompt), then the same step-up.
// Not here on purpose (02 §1.2 P2, 00-plan §11): partners, growth, campaigns, analytics, host jobs, domains, app links.
// Finance is in finance.ts; subscriptions and renewals are in desk.ts.

import { sendQuoteBody, type PaymentRequestInput, type Service, type ServiceGroup } from '@uzipsa/domain';

import { staffLogin } from './auth';
import type { Api } from './client';
import { call, download, page, type Query } from './http';
import type { UnlockKind } from './unlock';
import {
  bookingSchema,
  type AdminBookingDetail,
  type Booking,
  type ChatMessage,
  type ChatThread,
  type ContentItem,
  type Dashboard,
  type Json,
  parseMoney,
} from './v1';

const id = encodeURIComponent;

// ---- boot and sign-in helpers ----
export const getSetupState = (api: Api) => call<{ needs_admin: boolean; dev_mode?: boolean }>(api, 'GET', '/v1/setup');

/** First run: creates the owner with the setup code the install printed, then signs in. */
export async function createFirstAdmin(
  api: Api,
  input: { code: string; name: string; email: string; password: string },
) {
  await call(api, 'POST', '/v1/setup/admin', { body: input });
  await staffLogin(api, input.email, input.password);
}

/** A new or reset staff member sets a password with the code from SMS (or copied by an admin). */
export const redeemStaffCode = (api: Api, input: { phone: string; code: string; password: string }) =>
  call(api, 'POST', '/v1/auth/staff/code/redeem', { body: input });

/** Owner password reset with the one-hour code the server prints (서버 코드로 비밀번호 재설정). */
export const ownerReset = (api: Api, input: { email: string; code: string; new_password: string }) =>
  call(api, 'POST', '/v1/auth/staff/owner-reset', { body: input });

export const getDashboard = (api: Api) => call<Dashboard>(api, 'GET', '/v1/admin/dashboard');
/** The console home: the plain dashboard plus `home` (one round trip). */
export const getDashboardHome = (api: Api) =>
  call<Dashboard>(api, 'GET', '/v1/admin/dashboard', { query: { view: 'home' } });

// ---- 상담함 ----
export const adminThreads = (api: Api, cursor?: string | null) =>
  page<ChatThread>(api, '/v1/admin/threads', { audience: 'customer', cursor });
export const adminMessages = (api: Api, threadId: string, before?: string, limit = 50) =>
  call<ChatMessage[]>(api, 'GET', `/v1/admin/threads/${id(threadId)}/messages`, { query: { limit, before } });
export const adminMarkRead = (api: Api, threadId: string) =>
  call(api, 'POST', `/v1/admin/threads/${id(threadId)}/read`);
export const adminSendText = (api: Api, threadId: string, text: string) =>
  call<ChatMessage>(api, 'POST', `/v1/admin/threads/${id(threadId)}/messages`, { body: { kind: 'text', text } });

// ---- 예약 일정 and the payment request ----
export interface AdminBookingQuery extends Query {
  status?: 0 | 3 | -1 | null;
  /** Server-side stage filter; `visits` = paid, assigned and done (the paid calendar). */
  stage?: 'visits' | null;
  service?: string | null;
  from?: string | null;
  to?: string | null;
  q?: string | null;
  /** A service area's code: bookings in its districts. */
  area?: string | null;
  limit?: number;
  cursor?: string | null;
}

export const adminBookings = (api: Api, query: AdminBookingQuery = {}) =>
  page<Booking>(api, '/v1/admin/bookings', query, bookingSchema);

export async function adminBooking(api: Api, bookingId: string): Promise<AdminBookingDetail> {
  const d = await call<AdminBookingDetail>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}`);
  return { ...d, booking: parseMoney(bookingSchema, d?.booking) };
}
export const adminBookingQuotes = (api: Api, bookingId: string) =>
  call<Json[]>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/quotes`);

/**
 * 결제 요청: price, visit day and hour (within the owner's visit hours), note. 409 `quote_override_required` when the
 * price is far from the estimate: an admin confirms and sends again with `override`; a consultant cannot. A full slot
 * is refused.
 */
export const sendPaymentRequest = (api: Api, bookingId: string, input: PaymentRequestInput, override = false) =>
  call(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/send-quote`, { body: sendQuoteBody(input, override) });
export const resendPaymentRequest = (api: Api, bookingId: string) =>
  call(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/resend-quote`);
/** 완료 처리 (paid, no partner). */
export const completeBooking = (api: Api, bookingId: string) =>
  call(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/status`, { body: { status: 3 } });
/**
 * 취소 · 환불: null refunds everything paid; a number refunds at most that much (never more than was paid). A
 * consultant's cancel refunds nothing itself: the answer carries `refund_request_id` for an admin.
 */
export const adminCancelBooking = (api: Api, bookingId: string, refundAmount: number | null) =>
  call<Json>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/cancel`, {
    body: { refund_amount: refundAmount },
    idempotent: true,
  });

// ---- 서비스 가격 ----
export const adminServices = (api: Api) => call<Service[]>(api, 'GET', '/v1/admin/services');
export const createService = (api: Api, body: Json) => call(api, 'POST', '/v1/admin/services', { body });
export const updateService = (api: Api, code: string, body: Json) =>
  call(api, 'PUT', `/v1/admin/services/${id(code)}`, { body });
/** The server answers `{groups: [...]}`, like the public /v1/service-groups. */
export const adminServiceGroups = async (api: Api) =>
  (await call<{ groups?: ServiceGroup[] }>(api, 'GET', '/v1/admin/service-groups')).groups ?? [];
export const updateServiceGroup = (api: Api, code: string, body: Json) =>
  call(api, 'PUT', `/v1/admin/service-groups/${id(code)}`, { body });
/** `[[hour, capacity | null], …]`; an empty list means unlimited. */
export const getSlotCapacity = (api: Api) => call<[number, number | null][]>(api, 'GET', '/v1/admin/slot-capacity');
export const putSlotCapacity = (api: Api, caps: [number, number | null][]) =>
  call(api, 'PUT', '/v1/admin/slot-capacity', { body: caps });
export const getCancelPolicy = (api: Api) => call<Json>(api, 'GET', '/v1/policy/cancellation');
export const putCancelPolicy = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/cancel-policy', { body });

/** 고급 설정 groups: quote formula (hide `deposit_bps`: V1 pays in full), peak pricing, quality thresholds. */
export type PricingRule = 'quote-formula' | 'peak-pricing' | 'quality-thresholds';
export const getPricingRule = (api: Api, rule: PricingRule) => call<Json>(api, 'GET', `/v1/admin/${rule}`);
export const putPricingRule = (api: Api, rule: PricingRule, body: Json) =>
  call(api, 'PUT', `/v1/admin/${rule}`, { body });

// ---- 배너, 콘텐츠, 쿠폰 ----
export const adminContent = (api: Api) => call<ContentItem[]>(api, 'GET', '/v1/admin/content');
export const createContent = (api: Api, body: Json) => call<ContentItem>(api, 'POST', '/v1/admin/content', { body });
export const updateContent = (api: Api, contentId: string, body: Json) =>
  call<ContentItem>(api, 'PUT', `/v1/admin/content/${id(contentId)}`, { body });
export const deleteContent = (api: Api, contentId: string) => call(api, 'DELETE', `/v1/admin/content/${id(contentId)}`);
/** 쿠폰 발급: to the listed phones, or to everyone with `all_customers`. */
export const issueCoupons = (
  api: Api,
  body: { name: string; amount: number; service_code: string | null; phones: string[]; all_customers: boolean },
) => call<{ issued: number }>(api, 'POST', '/v1/admin/coupons', { body });

// ---- 고객, 직원, 내 계정 ----
export const adminCustomers = (api: Api, q?: string, cursor?: string | null) =>
  page<Json>(api, '/v1/admin/customers', { q, cursor });
export const staffList = (api: Api) => call<Json[]>(api, 'GET', '/v1/admin/staff');
/** `channel: 'copy'` answers the one-time code to show once. Only admins may give the admin role. */
export const inviteStaff = (
  api: Api,
  body: { name: string; email: string; phone: string; role: 'consultant' | 'admin'; channel: 'sms' | 'copy' },
) => call<Json>(api, 'POST', '/v1/admin/staff/invite', { body });
/** Owner gate (step-up) for owner or admin targets. */
export const resetStaffPassword = (api: Api, staffId: string, body: { channel: 'sms' | 'copy'; phone?: string }) =>
  call<Json>(api, 'POST', `/v1/admin/staff/${id(staffId)}/password-reset`, { body });
export const setStaffActive = (api: Api, staffId: string, active: boolean) =>
  call(api, 'POST', `/v1/admin/staff/${id(staffId)}/active`, { body: { active } });

// ---- 계정 관리 (feature.account_control): accounts below the viewer; admin rows are the developer's ----
export interface StaffAccess {
  factors: { totp: boolean; passkeys: number; recovery_left: number };
  sessions: number;
  last_login_at: string | null;
  failed_logins: number;
  locked: boolean;
  must_change: boolean;
  temp_expires_at: string | null;
  password_changed_at: string | null;
  /** M10.3: a sign-in found the password in a known breach (cleared by the next password set). */
  password_breached_at?: string | null;
}
export const staffAccess = (api: Api, staffId: string) =>
  call<StaffAccess>(api, 'GET', `/v1/admin/staff/${id(staffId)}/access`);
/** Step-up. The password is in this answer only: show it once, never keep it. */
export const issueTempPassword = (api: Api, staffId: string) =>
  call<{ password: string; expires_at: string }>(api, 'POST', `/v1/admin/staff/${id(staffId)}/temp-password`);
export const revokeStaffSessions = (api: Api, staffId: string) =>
  call(api, 'POST', `/v1/admin/staff/${id(staffId)}/sessions/revoke`);
export const unlockStaff = (api: Api, staffId: string) => call(api, 'POST', `/v1/admin/staff/${id(staffId)}/unlock`);
/** Developer gate. */
export const setStaffRole = (api: Api, staffId: string, role: 'consultant' | 'admin') =>
  call(api, 'PUT', `/v1/admin/staff/${id(staffId)}/role`, { body: { role } });
/** After a temporary-password sign-in: sets the account's own password with the token the sign-in answered. */
export const changeTempPassword = (api: Api, changeToken: string, newPassword: string) =>
  call(api, 'POST', '/v1/auth/staff/password/change', {
    body: { change_token: changeToken, new_password: newPassword },
  });

export const myAccount = (api: Api) => call<Json>(api, 'GET', '/v1/admin/me/account');
/** Needs only the current password (it is itself a password re-entry). */
export const changePassword = (api: Api, currentPassword: string, newPassword: string) =>
  call(api, 'POST', '/v1/admin/me/password', {
    body: { current_password: currentPassword, new_password: newPassword },
  });
/** Owner gate. */
export const setAlertPhone = (api: Api, phone: string) =>
  call(api, 'PUT', '/v1/admin/me/alert-phone', { body: { phone } });
/** Owner gate. */
export const signOutEverywhere = (api: Api) => call(api, 'POST', '/v1/admin/me/sign-out-all');
/** Developer gate: hands the developer role to another active admin; `confirm` is that admin's email, typed out. */
export const transferOwner = (api: Api, staffId: string, confirm: string) =>
  call(api, 'POST', '/v1/admin/owner/transfer', { body: { to: staffId, confirm } });

// ---- 설정 ----
export const adminSetup = (api: Api) => call<Json>(api, 'GET', '/v1/admin/setup');
export const saveBusiness = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/setup/business', { body });
/** Integration cards (V1 payments: `tosspayments` only). Owner gate for the payment card unless unlocked. */
export const saveIntegration = (api: Api, code: string, fields: Json) =>
  call(api, 'PUT', `/v1/admin/setup/${id(code)}`, { body: fields });
/** Connection test. Solapi also answers the cause details; `retry_dead_letters` resends recent failed texts once it passes. */
export const testIntegration = (api: Api, code: string, body?: { retry_dead_letters: boolean }) =>
  call<Json & { ok: boolean; code?: string; last_test?: string }>(api, 'POST', `/v1/admin/setup/${id(code)}/test`, {
    body,
  });
/** Owner gate: opens a short edit window (`unlock_expires_at`). */
export const unlockIntegration = (api: Api, code: string) =>
  call<Json>(api, 'POST', `/v1/admin/setup/${id(code)}/unlock`);
export const lockIntegration = (api: Api, code: string) => call(api, 'POST', `/v1/admin/setup/${id(code)}/lock`);
export const disconnectIntegration = (api: Api, code: string) => call(api, 'DELETE', `/v1/admin/setup/${id(code)}`);
export const adminPaymentMethods = (api: Api) => call<Json>(api, 'GET', '/v1/admin/payment-methods');
export const putPaymentMethods = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/payment-methods', { body });
/** Owner gate: store review account. */
export const putReviewAccount = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/setup/review', { body });
export const deleteReviewAccount = (api: Api) => call(api, 'DELETE', '/v1/admin/setup/review');

// ---- 기능 스위치 (개발자만), 환불 요청 ----
export interface AdminFeatures {
  features?: Record<string, boolean>;
  viewer_is_developer?: boolean;
}
/** Every staff member may read the switches; the console hides what the viewer cannot change. */
export const adminFeatures = (api: Api) => call<AdminFeatures>(api, 'GET', '/v1/admin/features');
// setFeature: developer.ts (developer-only calls, kept out of the store apps' bundles).
/** `{items: [{id, booking_id, amount (null = all), state, requested_by_name, refunded, created_at}]}`, pending first. */
export const refundRequests = (api: Api, bookingId: string) =>
  call<{ items: Json[] }>(api, 'GET', '/v1/admin/refund-requests', { query: { booking_id: bookingId } });
/** Every pending request (with `booking_number`), newest first: the admins' to-do list. */
export const pendingRefundRequests = (api: Api) =>
  call<{ items: Json[] }>(api, 'GET', '/v1/admin/refund-requests', { query: { state: 'pending' } });
/** Step-up: refunds through the gateway, once. */
export const approveRefundRequest = (api: Api, requestId: string) =>
  call<Json>(api, 'POST', `/v1/admin/refund-requests/${id(requestId)}/approve`);
/** Step-up: the customer gets no refund, so the password again. */
export const rejectRefundRequest = (api: Api, requestId: string) =>
  call<Json>(api, 'POST', `/v1/admin/refund-requests/${id(requestId)}/reject`);

// ---- 전화 주문 (feature.phone_orders): 손님 찾기·만들기, 사무실 메모, 태그, 브랜드, 유입 경로 ----
export type OfficeListKind = 'brands' | 'sources' | 'tags';
export interface OfficeListItem {
  id: number;
  name: string;
  /** Tags only: `#RRGGBB`. */
  color: string | null;
  active: boolean;
}
export interface OfficeLists {
  brands: OfficeListItem[];
  sources: OfficeListItem[];
  tags: OfficeListItem[];
}
export interface OfficeNote {
  id: number;
  body: string;
  staff_name: string | null;
  created_at: string;
}
export interface BookingOffice {
  brand_id: number | null;
  inflow_source_id: number | null;
  channel: 'app' | 'phone' | 'import';
  stage: string | null;
  version: number;
  tag_ids: number[];
  notes: OfficeNote[];
}
export interface PhoneOrderInput {
  phone: string;
  name?: string;
  service_code: string;
  visit_date: string;
  start_hour: number;
  road_address: string;
  detail?: string;
  area_pyeong?: number | null;
  house_state?: 'new' | 'old' | 'occupied' | null;
  time_slot?: 'morning' | 'afternoon' | 'between' | 'any' | null;
  brand_id?: number | null;
  inflow_source_id?: number | null;
  tag_ids?: number[];
  note?: string;
  estimate?: number | null;
}
/** Every row, switched-off ones too (old bookings keep them); pickers show the active ones. */
export const officeLists = (api: Api) => call<OfficeLists>(api, 'GET', '/v1/admin/office/lists');
/** Admin only. 409 `duplicate` for a name already there. */
export const addOfficeListItem = (api: Api, kind: OfficeListKind, name: string, color?: string) =>
  call<OfficeListItem>(api, 'POST', `/v1/admin/office/lists/${kind}`, { body: color ? { name, color } : { name } });
/** Admin only: rows are switched off, never deleted. */
export const setOfficeListItemActive = (api: Api, kind: OfficeListKind, itemId: number, active: boolean) =>
  call(api, 'PUT', `/v1/admin/office/lists/${kind}/${itemId}`, { body: { active } });
/** A phone call becomes a consultation booking; the customer is found by phone or made a guest. */
export const createPhoneOrder = (api: Api, body: PhoneOrderInput) =>
  call<{ booking: Booking; customer: { id: string; new: boolean; guest: boolean } }>(
    api,
    'POST',
    '/v1/admin/phone-orders',
    {
      body,
    },
  );
export const bookingOffice = (api: Api, bookingId: string) =>
  call<BookingOffice>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/office`);
/** Brand, source and the whole tag set; 409 `booking_changed` when `version` is not the one read. */
export const setBookingOffice = (
  api: Api,
  bookingId: string,
  body: { brand_id: number | null; inflow_source_id: number | null; tag_ids: number[]; version: number },
) => call<BookingOffice>(api, 'PUT', `/v1/admin/bookings/${id(bookingId)}/office`, { body });
export const addBookingNote = (api: Api, bookingId: string, body: string) =>
  call<BookingOffice>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/notes`, { body: { body } });
// ---- 예약금 링크, 입금 확인, 수동 환불 (M2.4, feature.office_money) ----
/** Texts the customer the 예약금 Toss link. `sent: false` when the text failed: the desk can pass `url` on. */
export const sendDepositLink = (api: Api, bookingId: string) =>
  call<{ url: string; amount: number; expires_at: string; sent: boolean }>(
    api,
    'POST',
    `/v1/admin/bookings/${id(bookingId)}/deposit-link`,
  );
/** Admin + step-up: a transfer to the office account counts as the deposit; the booking becomes offline-paid. */
export const confirmDeposit = (api: Api, bookingId: string, depositorName: string) =>
  call<Json>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/deposit-confirm`, {
    body: { depositor_name: depositorName },
  });
export interface ManualRefund {
  amount: number;
  bank: string;
  account_number: string;
  holder: string;
}
/** Admin + step-up: a manual refund request on an offline-paid booking; another admin approves it. */
export const requestManualRefund = (api: Api, bookingId: string, body: ManualRefund) =>
  call<Json>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/manual-refund`, { body });
/** Admin + step-up, audited: where to transfer an approved manual refund. */
export const manualRefundAccount = (api: Api, requestId: string) =>
  call<{ bank: string; account: string; holder: string }>(
    api,
    'GET',
    `/v1/admin/refund-requests/${id(requestId)}/account`,
  );
/** Admin + step-up, once: the office sent an approved bank refund; its account is never shown again. */
export const markRefundTransferred = (api: Api, requestId: string) =>
  call<Json>(api, 'POST', `/v1/admin/refund-requests/${id(requestId)}/transferred`);

// ---- 지급 계좌 (M2.4 maker-checker): who typed a change never approves it ----
/** Partners, team leaders, workers and the pool row (each with `kind`), at most 200. */
export const adminPros = (api: Api) => call<Json[]>(api, 'GET', '/v1/admin/pros');
/** `{items: [{pro_id, pro_name, kind, bank, account_last4, holder, changed_at, changed_by, changed_by_name, ...}]}`. */
export const payoutAccounts = (api: Api, state: 'pending' | 'all' = 'pending') =>
  call<{ items: Json[] }>(api, 'GET', '/v1/admin/payout-accounts', { query: { state } });
/** Admin + step-up: types a payee's account (team leaders and workers have no partner app); it waits for approval. */
export const changePayoutAccount = (
  api: Api,
  proId: string,
  body: { bank: string; account_number: string; holder: string },
) => call<Json>(api, 'PUT', `/v1/admin/payout-accounts/${id(proId)}`, { body });
/** Admin + step-up: approves the change listed with `changedAt` (409 account_changed when another replaced it). */
export const approvePayoutAccount = (api: Api, proId: string, changedAt: string) =>
  call<Json>(api, 'POST', `/v1/admin/payout-accounts/${id(proId)}/approve`, { body: { changed_at: changedAt } });

// ---- 정산 and 지급 (M5.2a, admin; everything that moves money or shows an account asks for the password again) ----
/** Settlement lines with `pro_name`, `team_name`, `number` (booking), at most 200; `state` filters. */
export const adminSettlements = (api: Api, state?: string | null) =>
  call<Json[]>(api, 'GET', '/v1/admin/settlements', { query: { state } });
/** Holds a pending line out of the next payout run, or releases a held one (409 settlement_state otherwise). */
export const holdSettlement = (api: Api, settlementId: string, hold: boolean) =>
  call<Json>(api, 'POST', `/v1/admin/settlements/${id(settlementId)}/hold`, { body: { hold } });
/** Payouts, newest first, with the withholding split (`income_tax`, `local_tax`, `net`); never an account number. */
export const adminPayouts = (api: Api, cursor?: string | null) =>
  page<Json>(api, '/v1/admin/settlements/payouts', { cursor });
/** Step-up: one requested payout per payee for everything due by `date` (today or earlier, yyyy-MM-dd). */
export const runPayouts = (api: Api, date: string) =>
  call<Json[]>(api, 'POST', '/v1/admin/settlements/run-payouts', { body: { date } });
export type PayoutAction = 'send' | 'confirm' | 'fail' | 'retry' | 'sync';
/** Step-up, idempotent: `send` moves money through Toss; `fail` needs a reason. Answers the payout's new state. */
export const payoutAction = (api: Api, payoutId: string, action: PayoutAction, reason?: string) =>
  call<{ id: string; state: string }>(api, 'POST', `/v1/admin/settlements/payouts/${id(payoutId)}/${action}`, {
    body: reason === undefined ? {} : { reason },
    idempotent: true,
  });
/** Step-up, audited: the bank details for a manual transfer; `amount` is net of withholding. */
export const payoutAccountReveal = (api: Api, payoutId: string) =>
  call<{ bank: string; holder: string; account: string; amount: number; gross: number }>(
    api,
    'GET',
    `/v1/admin/settlements/payouts/${id(payoutId)}/account`,
  );
/** Developer + step-up: the owner checked the Toss dashboard and states an unanswered send never left. */
export const payoutNotSent = (api: Api, payoutId: string) =>
  call<Json>(api, 'POST', `/v1/admin/settlements/payouts/${id(payoutId)}/not-sent`, { body: {} });
/** Step-up: freelancer (tax withheld) or business; applies to payouts made after it. */
export const setPayeeTaxType = (api: Api, proId: string, taxType: 'freelancer' | 'business') =>
  call<Json>(api, 'POST', `/v1/admin/settlements/partners/${id(proId)}/tax-type`, { body: { tax_type: taxType } });
export interface TossSellerInput {
  business_type: 'individual' | 'company';
  name: string;
  representative?: string;
  registration_no?: string;
  email: string;
  phone: string;
}
/** Step-up: registers the payee as a Toss seller (again after an account change); the account is the verified one. */
export const registerTossSeller = (api: Api, proId: string, body: TossSellerInput) =>
  call<{ seller_status: string; rev: number }>(api, 'POST', `/v1/admin/settlements/toss-sellers/${id(proId)}`, {
    body,
  });

// ---- 팀 앱 기기 (M3.1, feature.team_app): one bound phone per team leader or worker ----
/**
 * `pending` (default): fresh requests from a new phone; `all`: also the bound phones. Rows: `{id, actor_kind, actor_id,
 * name, phone, label, status, approved_via, created_at, approved_at}`.
 */
export const adminTeamDevices = (api: Api, state: 'pending' | 'all' = 'pending') =>
  call<Json[]>(api, 'GET', '/v1/admin/team/devices', { query: { state } });
/** Admin + step-up: the waiting phone takes over; the old phone's session ends. */
export const approveTeamDeviceOffice = (api: Api, deviceId: string) =>
  call<Json>(api, 'POST', `/v1/admin/team/devices/${id(deviceId)}/approve`, { body: {} });
/** Admin + step-up: ends a bound phone (lost, stolen) or turns a request down; that phone signs in again from scratch. */
export const revokeTeamDevice = (api: Api, deviceId: string) =>
  call<Json>(api, 'POST', `/v1/admin/team/devices/${id(deviceId)}/revoke`, { body: {} });
// putTeamReview, deleteTeamReview: developer.ts.

// ---- 기재사항 링크 (M2.2, feature.intake_link) ----
/** The link state and the customer's submission for one booking; `enabled` false: the switch is off, show nothing. */
export interface IntakeState {
  enabled: boolean;
  link_active?: boolean;
  expires_at?: string | null;
  /** A new link may be issued now (before team assignment, visit day not past). */
  can_issue?: boolean;
  submitted_at?: string | null;
  area_pyeong?: number | null;
  house_state?: 'new' | 'old' | 'occupied' | null;
  time_slot?: 'morning' | 'afternoon' | 'between' | 'any' | null;
  depositor_name?: string | null;
  legal_dong_code?: string | null;
  /** `{preferred_date, juso_district_code, pipa_version, address_unverified?}`. */
  answers?: Json | null;
  /** `{pipa_version, pipa_agreed_at, contract: {id, title, ...} | null, contract_agreed_at}`. */
  contract_snapshot?: Json | null;
  entry_code_set?: boolean;
}
export const bookingIntake = (api: Api, bookingId: string) =>
  call<IntakeState>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/intake`);
/** A new link (the old one stops working). The URL holds the token and is shown only in this answer. */
export const issueIntakeLink = (api: Api, bookingId: string) =>
  call<{ url: string; expires_at: string }>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/intake-link`);
export const revokeIntakeLink = (api: Api, bookingId: string) =>
  call(api, 'DELETE', `/v1/admin/bookings/${id(bookingId)}/intake-link`);
/** `submitted` (newest first) or `pending` (a live link, nothing sent yet); at most 100 rows. */
export const intakeList = (api: Api, state: 'submitted' | 'pending') =>
  call<{ enabled: boolean; items: Json[] }>(api, 'GET', '/v1/admin/intake', { query: { state } });

// ---- 상담 신청과 견적 단가 (feature.leads, M2.6): off, every call answers 404 ----
export interface LeadFilter {
  status?: string;
  kind?: string;
  assigned?: 'me' | 'none';
  phone?: string;
}
/** `{items: [{id, kind, phone, name, payload, options, estimate, status, assigned_to, assigned_name, note, booking_id, created_at}]}`. */
export const leads = (api: Api, filter: LeadFilter = {}) =>
  call<{ items: Json[] }>(api, 'GET', '/v1/admin/leads', { query: { ...filter } });
/** Fields left out stay; `assigned_to`: staff id, `"me"` or `""` (nobody); `note: ""` clears it. */
export const updateLead = (
  api: Api,
  leadId: string,
  body: { status?: string; assigned_to?: string; note?: string; booking_id?: string },
) => call<Json>(api, 'PUT', `/v1/admin/leads/${id(leadId)}`, { body });
/** Step-up. CSV for the outside partner (blind seller, internet counselor). */
export const exportLeads = (api: Api, kind: string, status?: string) =>
  download(api, 'GET', '/v1/admin/leads/export', { query: { kind, status } });
/** `{items, adjustments, addons, brands, sources, regions}`. */
export const priceMatrix = (api: Api) => call<Json>(api, 'GET', '/v1/admin/price-matrix');
export const createPriceRow = (api: Api, body: Json) => call<Json>(api, 'POST', '/v1/admin/price-matrix', { body });
export const updatePriceRow = (api: Api, rowId: number, body: Json) =>
  call<Json>(api, 'PUT', `/v1/admin/price-matrix/${rowId}`, { body });
/** `{adjustments: [{kind, code, multiplier}], addons: [{code, name, price, active}]}`. */
export const putPriceExtras = (api: Api, body: Json) => call<Json>(api, 'PUT', '/v1/admin/price-extras', { body });
/** `{quote: {total, low, high, tier_price_per_pyeong, …} | null}`; null when no active row matches. */
export const priceQuote = (api: Api, query: Query) =>
  call<{ quote: Json | null }>(api, 'GET', '/v1/admin/price-matrix/quote', { query });

// ---- P1: 운영 규칙, 알림 문구, 시스템 상태, 활동 기록, 개인정보, 후기 ----
export type SettingsGroup = 'business' | 'marketing' | 'points' | 'quality' | 'ops' | 'access' | 'cutover';
/** `{group, items: [{key, type, value, default, min?, max?, max_length?, tighten, applies, read_only, source}]}`. */
export const getSettings = (api: Api, group: SettingsGroup) => call<Json>(api, 'GET', `/v1/admin/settings/${group}`);
/** Body `{values: {key: value | null}}`; null puts a key back to its default. */
export const putSettings = (api: Api, group: SettingsGroup, body: Json) =>
  call(api, 'PUT', `/v1/admin/settings/${group}`, { body });

/** `{items: [{kind, label, variables, ko: {default, custom|null}, en: {…}}]}`. */
export const notifyTemplates = (api: Api) => call<{ items: Json[] }>(api, 'GET', '/v1/admin/notify-templates');
export const putNotifyTemplate = (api: Api, kind: string, lang: string, text: { title: string; body: string }) =>
  call(api, 'PUT', `/v1/admin/notify-templates/${id(kind)}/${id(lang)}`, { body: text });
export const previewNotifyTemplate = (api: Api, body: { kind: string; locale: string; title: string; body: string }) =>
  call<Json>(api, 'POST', '/v1/admin/notify-templates/preview', { body });
export const resetNotifyTemplate = (api: Api, kind: string, lang: string) =>
  call(api, 'DELETE', `/v1/admin/notify-templates/${id(kind)}/${id(lang)}`);

// ---- 문자 문안 (feature.sms.customer): office texts to a booking's customer ----
export interface SmsTemplates {
  enabled?: boolean;
  throttle_minutes?: number;
  items?: { kind: string; title: string | null; body: string | null; variables: string[] }[];
  samples?: Record<string, string>;
}
/** Every staff member reads; admins save. */
export const smsTemplates = (api: Api) => call<SmsTemplates>(api, 'GET', '/v1/admin/sms-templates');
/** Answers `{ok, preview}` (the text with sample values), or 400 with the reason it cannot be saved. */
export const putSmsTemplate = (api: Api, kind: string, text: { title: string; body: string }) =>
  call<Json>(api, 'PUT', `/v1/admin/sms-templates/${id(kind)}`, { body: text });
/** `{enabled, items: [{id, kind, body (account masked), account, sent_by_name, at, status: sent|pending|failed}]}`. */
export const bookingSms = (api: Api, bookingId: string) =>
  call<{ enabled?: boolean; items?: Json[] }>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/sms`);
/** `{body, throttled_until}` with live values, or 409 with why it cannot go. */
export const previewBookingSms = (api: Api, bookingId: string, kind: string) =>
  call<Json>(api, 'GET', `/v1/admin/bookings/${id(bookingId)}/sms/${id(kind)}`);
export const sendBookingSms = (api: Api, bookingId: string, kind: string) =>
  call<Json>(api, 'POST', `/v1/admin/bookings/${id(bookingId)}/sms/${id(kind)}`);

export const opsStatus = (api: Api) => call<Json>(api, 'GET', '/v1/admin/ops/status');
export const getOpsAlerts = (api: Api) => call<Json>(api, 'GET', '/v1/admin/ops/alerts');
export const putOpsAlerts = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/ops/alerts', { body });
export const getAdminConfig = (api: Api) => call<Json>(api, 'GET', '/v1/admin/config');
/** `{flags, maintenance: {on, message}}`. */
export const putAdminConfig = (api: Api, body: Json) => call(api, 'PUT', '/v1/admin/config', { body });
export const clientErrors = (api: Api, limit = 50) =>
  call<{ items: Json[] }>(api, 'GET', '/v1/admin/client-errors', { query: { limit } });

export const auditLog = (
  api: Api,
  query: { actor_role?: string; action?: string; from?: string; to?: string; cursor?: string | null } = {},
) => page<Json>(api, '/v1/admin/audit', query);

export const privacyRequests = (api: Api) => call<Json[]>(api, 'GET', '/v1/admin/privacy/requests');
/** Customers with this phone: `[{id, name, phone, bookings}]`. */
export const privacyCustomer = (api: Api, phone: string) =>
  call<Json[]>(api, 'GET', '/v1/admin/privacy/customers', { query: { phone } });
/** Step-up. CSV bytes. */
export const privacyExport = (api: Api, customerId: string) =>
  download(api, 'GET', `/v1/admin/privacy/customers/${id(customerId)}/export`, { query: { format: 'csv' } });
/** Step-up; idempotent. `phone` is the customer's number typed again: the server refuses a mismatch. */
export const privacyDelete = (api: Api, customerId: string, phone: string) =>
  call(api, 'POST', `/v1/admin/privacy/customers/${id(customerId)}/delete`, { body: { phone }, idempotent: true });

/** Review moderation (customers write reviews in V1): hide or show. */
export const adminReviews = (api: Api) => call<Json[]>(api, 'GET', '/v1/admin/reviews');
export const setReviewHidden = (api: Api, bookingId: string, hidden: boolean) =>
  call(api, 'PUT', `/v1/admin/reviews/${id(bookingId)}`, { body: { hidden } });

// ---- 배정 board (feature.team_app; 404 while off) ----
export interface BoardLeader {
  id: string;
  name: string | null;
  team_name: string | null;
  /** False for a leader suspended after being given jobs that day: shown so the jobs can be moved off. */
  live: boolean;
}
export interface BoardJob {
  id: string;
  number: string;
  service_code: string;
  start_hour: number;
  minutes: number | null;
  status: number;
  leader_id: string | null;
  team_name: string | null;
  version: number;
  started: boolean;
  movable: boolean;
  area: string;
  customer_name: string;
  /** The team app's field step, live over `job.progress`; null before the crew arrives (or on an older server). */
  progress?: 'arrived' | 'started' | 'done' | null;
}
export interface BoardWorker {
  id: string;
  name: string;
  leader_id: string | null;
  day_status: 'pending' | 'accepted' | 'rejected' | 'auto_accepted' | null;
}
export interface AssignBoard {
  date: string;
  leaders: BoardLeader[];
  jobs: BoardJob[];
  workers: BoardWorker[];
}
export const assignBoard = (api: Api, date: string) =>
  call<AssignBoard>(api, 'GET', '/v1/admin/assign/board', { query: { date } });
/** All or nothing; a job changed since the board loaded answers 409 `booking_changed`. `null` unassigns. */
export const assignJobs = (api: Api, jobs: readonly Pick<BoardJob, 'id' | 'version'>[], leaderId: string | null) =>
  call<{ changed: number }>(api, 'POST', '/v1/admin/assign', {
    body: { items: jobs.map((j) => ({ id: j.id, version: j.version })), leader_id: leaderId },
  });
/** Exchanges two leaders' jobs (not started) and workers for the day. */
export const swapLeaders = (api: Api, date: string, a: string, b: string) =>
  call<{ jobs: number; workers: number }>(api, 'POST', '/v1/admin/assign/swap', {
    body: { date, leader_a: a, leader_b: b },
  });
/** A pool worker joins a leader for the day; `null` takes the worker off it. */
export const setCrewDay = (api: Api, date: string, memberId: string, leaderId: string | null) =>
  call(api, 'PUT', '/v1/admin/assign/crew-days', { body: { date, member_id: memberId, leader_id: leaderId } });

// ---- 작업자 인력풀 (M3.3, feature.team_app; 404 while off) ----
export interface PoolWorker {
  id: string;
  name: string;
  phone: string;
  status: 'pending_approval' | 'active';
  base_day_wage: number | null;
}
export interface CrewRequest {
  id: number;
  date: string;
  leader_id: string;
  leader_name: string;
  /** Set on a leader's proposal of that worker. */
  member_id: string | null;
  member_name: string | null;
  headcount: number;
  note: string | null;
  status: 'open' | 'approved' | 'declined' | 'cancelled';
  created_at: string;
}
export const poolWorkers = (api: Api) => call<{ workers: PoolWorker[] }>(api, 'GET', '/v1/admin/workers');
/** Admin only; 409 `worker_exists` for a phone already in the pool (a removed worker's phone brings them back). */
export const addPoolWorker = (api: Api, name: string, phone: string, baseDayWage: number | null) =>
  call<{ id: string }>(api, 'POST', '/v1/admin/workers', {
    body: { name, phone, base_day_wage: baseDayWage },
  });
/** Admin only; `null` clears the wage. Coming days offered without a wage get the new one. */
export const setPoolWage = (api: Api, workerId: string, baseDayWage: number | null) =>
  call<{ days_filled: number }>(api, 'PUT', `/v1/admin/workers/${id(workerId)}/wage`, {
    body: { base_day_wage: baseDayWage },
  });
/** Admin only: sign-in ends and the worker's coming days are removed. */
export const removePoolWorker = (api: Api, workerId: string) =>
  call<{ days_removed: number }>(api, 'POST', `/v1/admin/workers/${id(workerId)}/remove`);
export const crewRequests = (api: Api, status: CrewRequest['status'] = 'open') =>
  call<{ requests: CrewRequest[] }>(api, 'GET', '/v1/admin/crew-requests', { query: { status } });
/** Approve offers the day to `memberIds` (default: the proposed worker); 409 `worker_taken` / `worker_day_off`. */
export const decideCrewRequest = (api: Api, requestId: number, approve: boolean, memberIds?: readonly string[]) =>
  call<{ status: string; offered: number }>(api, 'POST', `/v1/admin/crew-requests/${requestId}/decide`, {
    body: memberIds && memberIds.length > 0 ? { approve, member_ids: memberIds } : { approve },
  });

// ---- 팀 (M3.5, feature.team_app): crew stats, crew chat threads and crew notices ----
/** One leader's (or all leaders') numbers over visit dates; rates are null while nothing was measured. */
export interface CrewTally {
  jobs_assigned: number;
  jobs_done: number;
  jobs_cancelled: number;
  /** Final price plus 추가금 of done jobs, in won. */
  revenue: number;
  rating_avg: number | null;
  rating_count: number;
  checked_in: number;
  on_time: number;
  /** 0..1: check-ins by the booked start plus ten minutes. */
  on_time_rate: number | null;
}
export interface OfficeTeamStats {
  from: string;
  to: string;
  totals: CrewTally;
  leaders: (CrewTally & { id: string; name: string | null; team_name: string | null })[];
}
/** At most 62 days. */
export const officeTeamStats = (api: Api, from: string, to: string) =>
  call<OfficeTeamStats>(api, 'GET', '/v1/admin/team-stats', { query: { from, to } });

/** A crew thread: the office answers it with adminMessages/adminSendText/adminMarkRead like any thread. */
export interface CrewThread extends ChatThread {
  role: 'team_leader' | 'worker';
  member_id: string | null;
  person_name: string | null;
  team_name: string | null;
}
export const crewThreads = (api: Api) => call<CrewThread[]>(api, 'GET', '/v1/admin/crew-threads');

export type CrewAudience = 'all' | 'leaders' | 'workers';
export interface CrewNotice {
  id: number;
  audience: CrewAudience;
  title: string;
  body: string;
  pinned: boolean;
  active: boolean;
  created_at: string;
  updated_at: string;
}
export interface CrewNoticeInput {
  audience: CrewAudience;
  title: string;
  body: string;
  pinned: boolean;
  active?: boolean;
}
export const crewNotices = (api: Api) => call<CrewNotice[]>(api, 'GET', '/v1/admin/crew-notices');
/** Admin only; the crews in the audience get a push. */
export const createCrewNotice = (api: Api, input: CrewNoticeInput) =>
  call<{ id: number }>(api, 'POST', '/v1/admin/crew-notices', { body: input });
export const updateCrewNotice = (api: Api, noticeId: number, input: CrewNoticeInput) =>
  call(api, 'PUT', `/v1/admin/crew-notices/${noticeId}`, { body: input });
export const deleteCrewNotice = (api: Api, noticeId: number) =>
  call(api, 'DELETE', `/v1/admin/crew-notices/${noticeId}`);

// ---- 회사 금고 (M10.4, feature.company_vault): shared logins, authenticator codes, notes and documents ----
export type VaultKind = 'login' | 'totp' | 'note' | 'document';
export type VaultShareScope = 'role' | 'crew' | 'staff';
export interface VaultShare {
  scope: VaultShareScope;
  /** role: 'admin' | 'staff' | 'team'; crew: a team leader's id; staff: a staff id. */
  ref: string;
}
export interface VaultItem {
  id: string;
  kind: VaultKind;
  title: string;
  url: string | null;
  username: string | null;
  file_name: string | null;
  updated_at: string;
  /** Admins and the developer only: may this viewer edit and share it, and to whom it is shared. */
  editable?: boolean;
  shares?: VaultShare[];
}
export interface VaultItemInput {
  kind?: VaultKind;
  title: string;
  url?: string | null;
  username?: string | null;
  /** Omit on edit to keep the stored one. A totp item takes the base32 seed. */
  secret?: string;
  file_b64?: string;
  file_name?: string;
}
/** A login or note's secret, or a document's file. Shown, never kept: no query cache holds it. */
export interface VaultSecret {
  secret?: string;
  file_b64?: string;
  file_name?: string;
}
const vaultItem = (itemId: string) => `/v1/staff/vault/items/${id(itemId)}`;
/** The items shared to the viewer (an admin also sees what admins manage, with its shares). */
export const vaultItems = (api: Api) => call<{ items: VaultItem[] }>(api, 'GET', '/v1/staff/vault/items');
/** Step-up. Audited and limited per hour. */
export const revealVaultItem = (api: Api, itemId: string) =>
  call<VaultSecret>(api, 'POST', `${vaultItem(itemId)}/reveal`);
/** Step-up. Audited as a copy. */
export const copyVaultItem = (api: Api, itemId: string) => call<VaultSecret>(api, 'POST', `${vaultItem(itemId)}/copy`);
/** Step-up. The current 6-digit code and the seconds it stays valid; the seed never leaves the server. */
export const vaultTotp = (api: Api, itemId: string) =>
  call<{ code: string; expires_in: number }>(api, 'GET', `${vaultItem(itemId)}/totp`);
export const createVaultItem = (api: Api, input: VaultItemInput) =>
  call<{ id: string }>(api, 'POST', '/v1/admin/vault/items', { body: input });
export const updateVaultItem = (api: Api, itemId: string, input: VaultItemInput) =>
  call(api, 'PUT', `/v1/admin/vault/items/${id(itemId)}`, { body: input });
export const deleteVaultItem = (api: Api, itemId: string) => call(api, 'DELETE', `/v1/admin/vault/items/${id(itemId)}`);
/** Replaces the shares; only ranks below the viewer (403 otherwise). */
export const setVaultShares = (api: Api, itemId: string, shares: VaultShare[]) =>
  call(api, 'PUT', `/v1/admin/vault/items/${id(itemId)}/shares`, { body: { shares } });
/** Developer gate: every item key moves to a new vault key version. */
export const rotateVaultKeys = (api: Api) =>
  call<{ version: number; items: number }>(api, 'POST', '/v1/admin/vault/rotate');
/** Team app: logins shared to the team or to this leader's crew. */
export const teamVaultItems = (api: Api) => call<{ items: VaultItem[] }>(api, 'GET', '/v1/team/vault/items');
export const teamRevealVaultItem = (api: Api, itemId: string) =>
  call<VaultSecret>(api, 'POST', `/v1/team/vault/items/${id(itemId)}/reveal`);
// ---- 로그인 방식 (M10.2, feature.sign_in_choices): own sign-in, the minimums, console phone unlocks ----
export type SignInFactor = 'password' | 'totp' | 'passkey';
export interface SignInDevice {
  id: string;
  platform: 'ios' | 'android';
  unlock_kind: UnlockKind;
  created_at: string;
  last_seen_at: string;
  /** False once the phone's session ended (signed out, revoked, expired). */
  signed_in: boolean;
}
export interface MySignIn {
  minimum: SignInFactor;
  meets: boolean;
  /** The minimum is a passkey and none answers on this host yet. */
  passkey_due: boolean;
  preferred: 'passkey' | 'totp' | null;
  methods: string[];
  passkeys_allowed: boolean;
  devices: SignInDevice[];
}
export const mySignIn = (api: Api) => call<MySignIn>(api, 'GET', '/v1/admin/me/sign-in');
export const setSignInPreferred = (api: Api, preferred: 'passkey' | 'totp' | null) =>
  call(api, 'PUT', '/v1/admin/me/sign-in', { body: { preferred } });
/** The console app on a phone records its unlock; the refresh token only proves which session it is (never kept). */
export const registerStaffDevice = (
  api: Api,
  body: { platform: 'ios' | 'android'; unlock_kind: UnlockKind; refresh_token: string },
) => call<{ id: string; unlock_kind: UnlockKind }>(api, 'POST', '/v1/staff/devices', { body });
/** Signs that phone out. */
export const forgetStaffDevice = (api: Api, deviceId: string) =>
  call(api, 'DELETE', `/v1/staff/devices/${id(deviceId)}`);
export interface AccessPolicy {
  on: boolean;
  stored: { auth_min_admin: SignInFactor; auth_min_staff: SignInFactor; auth_min_team: 'device' | 'unlock' };
  choices: Record<string, string[]>;
  /** Active accounts per stored role below their minimum: they set a factor up at their next sign-in. */
  below: Record<string, number>;
  team_phones_without_unlock: number;
}
export const accessPolicy = (api: Api) => call<AccessPolicy>(api, 'GET', '/v1/admin/access/policy');
export const staffDevices = (api: Api, staffId: string) =>
  call<{ devices: SignInDevice[] }>(api, 'GET', `/v1/admin/staff/${id(staffId)}/devices`);
/** An admin account's phone needs the developer (step-up). */
export const revokeStaffDevice = (api: Api, staffId: string, deviceId: string) =>
  call(api, 'POST', `/v1/admin/staff/${id(staffId)}/devices/${id(deviceId)}/revoke`);
// ---- 접근 점검 (feature.access_review): accounts below the viewer, their sign-in state, stale accounts ----
export interface AccessRow {
  kind: 'staff' | 'team';
  id: string;
  name: string;
  /** Staff only. */
  email: string | null;
  rank: 'admin' | 'staff' | 'team';
  role: string;
  active: boolean;
  /** `stale`: switched off by the stale-accounts job; null: by hand or still on. */
  disabled_reason: string | null;
  /** Staff only. */
  factors: { totp: boolean; passkeys: number } | null;
  last_login_at: string | null;
  last_active_at: string | null;
  devices: number;
  must_change: boolean | null;
}
export const accessReview = (api: Api) => call<{ accounts: AccessRow[] }>(api, 'GET', '/v1/admin/access/review');
/** Step-up. Names and emails of every account below the viewer. */
export const exportAccessReview = (api: Api) => download(api, 'GET', '/v1/admin/access/review.csv');
export interface StalePreview {
  days: number;
  includes_admins: boolean;
  /** The daily job is switching accounts off (switch on and days above 0). */
  running: boolean;
  accounts: { id: string; name: string; role: string; last_active_at: string | null }[];
}
/** Who the stale-accounts job would switch off; `days` tries a number before it is saved. Reads only. */
export const stalePreview = (api: Api, days?: number) =>
  call<StalePreview>(api, 'GET', '/v1/admin/access/stale-preview', { query: { days } });
/** M7.5 (feature.cutover_tools): each old system's newest committed import run, for the owner to sign off. */
export interface CutoverSignOffRow {
  source: 'counselor' | 'cleanus' | 'brain';
  last_import: {
    id: string;
    committed_at: string | null;
    report_hash: string | null;
    summary_ko: string | null;
  } | null;
  signed: { batch_id: string; at: string | null; by: string | null } | null;
}
export const cutoverSignOffs = (api: Api) =>
  call<{ sources: CutoverSignOffRow[] }>(api, 'GET', '/v1/admin/cutover/sign-off');
/** Step-up. Signs the reconciliation report of exactly this run (its hash); an audit row records it. */
export const signOffCutover = (api: Api, source: CutoverSignOffRow['source'], batchId: string, reportHash: string) =>
  call<CutoverSignOffRow>(api, 'POST', `/v1/admin/cutover/${encodeURIComponent(source)}/sign-off`, {
    body: { batch_id: batchId, report_hash: reportHash },
  });
/** M14.4 a before/after photo pair for the website slider; `before`/`after` come back as signed preview URLs. */
export interface ShowcasePair {
  id: string;
  before: string;
  after: string;
  width: number;
  height: number;
  caption_ko: string;
  caption_en: string;
  shown: boolean;
  created_at: string;
}
export interface ShowcaseInput {
  before_url: string;
  after_url: string;
  caption_ko: string;
  caption_en: string;
  shown: boolean;
}
export const adminShowcase = (api: Api) => call<ShowcasePair[]>(api, 'GET', '/v1/admin/showcase');
/** Admin+. 400 `file_too_large` (over 3 MB), `unsupported_image`, `invalid_dimensions`, `aspect_mismatch`, `invalid_caption`. */
export const createShowcase = (api: Api, body: ShowcaseInput) =>
  call<{ id: string }>(api, 'POST', '/v1/admin/showcase', { body });
export const updateShowcase = (
  api: Api,
  pairId: string,
  body: Pick<ShowcaseInput, 'caption_ko' | 'caption_en' | 'shown'>,
) => call(api, 'PUT', `/v1/admin/showcase/${id(pairId)}`, { body });
export const deleteShowcase = (api: Api, pairId: string) => call(api, 'DELETE', `/v1/admin/showcase/${id(pairId)}`);

// ---- design v1.9 server gaps (M18.1) ----

/** k01a (switch password_link; 404 while off): the same `{ok}` for any email; the link goes by SMS to the account's phone. */
export const requestPasswordLink = (api: Api, email: string) =>
  call(api, 'POST', '/v1/auth/staff/password-link', { body: { email } });
/** 400 `link_invalid` (used, expired or unknown), `weak_password`, `password_reused`. */
export const redeemPasswordLink = (api: Api, token: string, password: string) =>
  call(api, 'POST', '/v1/auth/staff/password-link/redeem', { body: { token, password } });

/** k08d 정책대로 자동 환불 (admin). */
export const getAutoRefund = (api: Api) => call<{ on: boolean }>(api, 'GET', '/v1/admin/cancel-policy/auto-refund');
export const putAutoRefund = (api: Api, on: boolean) =>
  call<{ on: boolean }>(api, 'PUT', '/v1/admin/cancel-policy/auto-refund', { body: { on } });

/** x07: when a kind is given. */
export type CouponMoment = 'signup' | 'review' | 'banner' | 'manual';
export interface CouponKind {
  id: string;
  name: string;
  amount: number;
  service_code: string | null;
  moment: CouponMoment;
  expires_on: string | null;
  valid_days: number | null;
  active: boolean;
  given: number;
  used: number;
}
export interface CouponKindInput {
  name: string;
  amount: number;
  service_code: string | null;
  moment: CouponMoment;
  expires_on: string | null;
  valid_days: number | null;
  active: boolean;
  /** 직접 주기: given with the save. */
  phones: string[];
  all_customers: boolean;
}
export const couponKinds = (api: Api) => call<CouponKind[]>(api, 'GET', '/v1/admin/coupon-kinds');
/** 400 `invalid_coupon`. */
export const createCouponKind = (api: Api, body: CouponKindInput) =>
  call<{ id: string; issued: number }>(api, 'POST', '/v1/admin/coupon-kinds', { body });
export const updateCouponKind = (api: Api, kindId: string, body: CouponKindInput) =>
  call<{ id: string; issued: number }>(api, 'PUT', `/v1/admin/coupon-kinds/${id(kindId)}`, { body });

/** k08e: sample bookings and customers the demo load made. */
export const sampleDataCount = (api: Api) => call<{ count: number }>(api, 'GET', '/v1/admin/sample-data');
/** Step-up. Removes only what the demo load wrote. */
export const clearSampleData = (api: Api) =>
  call(api, 'POST', '/v1/admin/sample-data/clear', { body: { confirm: true } });

/** x02b 계정 삭제. Step-up; an admin account is the developer's. */
export const deleteStaff = (api: Api, staffId: string) => call(api, 'DELETE', `/v1/admin/staff/${id(staffId)}`);

/** 서비스 가격 › 서비스 지역 (M26.3): the office's areas in order, and the nationwide 시·도 › 시·군·구 list to add from. */
export interface ServiceArea {
  code: string;
  name: string;
  name_en: string | null;
  sort: number;
  active: boolean;
  /** The district code prefixes the area covers. */
  districts: string[];
}
export interface AreaDistrict {
  code: string;
  name: string;
  name_en: string;
  /** The name a new area starts with (광주 남구 for a 구 of a metropolitan city). */
  label: string;
  label_en: string;
}
export interface AreaProvince {
  code: string;
  name: string;
  name_en: string;
  districts: AreaDistrict[];
}
export interface ServiceAreas {
  items: ServiceArea[];
  provinces: AreaProvince[];
}
/** `code` for an area already saved, `district` to add one from the list. */
export interface ServiceAreaInput {
  code: string | null;
  district: string | null;
  name: string;
  name_en: string | null;
  active: boolean;
}
export const serviceAreas = (api: Api) => call<ServiceAreas>(api, 'GET', '/v1/admin/service-areas');
/** The whole ordered list; an area left out is switched off. 400 `invalid_service_area`: a blank name or an area twice. */
export const saveServiceAreas = (api: Api, items: ServiceAreaInput[]) =>
  call<ServiceAreas>(api, 'PUT', '/v1/admin/service-areas', { body: { items } });
