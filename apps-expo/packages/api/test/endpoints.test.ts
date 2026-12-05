import { describe, expect, it } from '@jest/globals';

import * as v1 from '../src';
import type { Api } from '../src';
import { breachTest, customerWebCheck } from '../src/developer';
import { fakeApi } from '../src/testing';

// The contract table: every V1 call, the method and path it must use, and the body it must send.
// `[name, call, method, path + query, body?]`; paged calls get an array answer.

type Row = [string, (api: Api) => Promise<unknown>, string, string, unknown?];

const addr = { kind: 'apt', label: '집', road_address: 'r', detail: 'd', district_code: '11', size_pyeong: 20 };

const KIND = {
  name: 'n',
  amount: 5000,
  service_code: null,
  moment: 'manual' as const,
  expires_on: null,
  valid_days: 60,
  active: true,
  phones: ['01012345678'],
  all_customers: false,
};

const DRAFT = { service_code: 's', address_id: 'a1', visit_date: '2026-12-10', start_hour: 9 };
const PAY_NOW_BODY = { ...DRAFT, unit_index: null, coupon_id: null, consult: false };

const customer: Row[] = [
  ['getMe', (a) => v1.getMe(a), 'GET', '/v1/me'],
  ['updateMe', (a) => v1.updateMe(a, { name: '김' }), 'PATCH', '/v1/me', { name: '김' }],
  ['deleteMe', (a) => v1.deleteMe(a), 'DELETE', '/v1/me'],
  ['getConsents', (a) => v1.getConsents(a), 'GET', '/v1/me/consents'],
  ['putConsents', (a) => v1.putConsents(a, []), 'PUT', '/v1/me/consents', { consents: [] }],
  ['exportMe', (a) => v1.exportMe(a), 'GET', '/v1/me/export'],
  ['myBookingIntake', (a) => v1.myBookingIntake(a, 'b1'), 'GET', '/v1/bookings/b1/intake'],
  [
    'submitMyBookingIntake',
    (a) => v1.submitMyBookingIntake(a, 'b1', { road_address: 'r' }),
    'POST',
    '/v1/bookings/b1/intake',
    { road_address: 'r' },
  ],
  ['bookingTimeline', (a) => v1.bookingTimeline(a, 'b1'), 'GET', '/v1/bookings/b1/timeline'],
  [
    'lookupOldBooking',
    (a) => v1.lookupOldBooking(a, 'BR-1', '010'),
    'POST',
    '/v1/bookings/alias-lookup',
    { number: 'BR-1', phone: '010' },
  ],
  ['getFeatures', (a) => v1.getFeatures(a), 'GET', '/v1/features'],
  ['listAddresses', (a) => v1.listAddresses(a), 'GET', '/v1/me/addresses'],
  ['createAddress', (a) => v1.createAddress(a, addr), 'POST', '/v1/me/addresses', addr],
  ['updateAddress', (a) => v1.updateAddress(a, 'x/1', addr), 'PUT', '/v1/me/addresses/x%2F1', addr],
  ['deleteAddress', (a) => v1.deleteAddress(a, 'a1'), 'DELETE', '/v1/me/addresses/a1'],
  ['searchAddress', (a) => v1.searchAddress(a, '강남'), 'GET', '/v1/address/search?q=%EA%B0%95%EB%82%A8&page=1'],
  ['listCoupons', (a) => v1.listCoupons(a), 'GET', '/v1/me/coupons'],
  ['claimCouponKind', (a) => v1.claimCouponKind(a, 'k/1'), 'POST', '/v1/me/coupon-kinds/k%2F1/claim'],
  ['listNotifications', (a) => v1.listNotifications(a), 'GET', '/v1/me/notifications'],
  ['markNotificationsRead', (a) => v1.markNotificationsRead(a), 'POST', '/v1/me/notifications/read'],
  [
    'registerPushToken',
    (a) => v1.registerPushToken(a, 't', 'ios'),
    'POST',
    '/v1/me/push-token',
    { token: 't', platform: 'ios' },
  ],
  ['deletePushToken', (a) => v1.deletePushToken(a, 't'), 'DELETE', '/v1/me/push-token', { token: 't' }],
  ['listServices', (a) => v1.listServices(a), 'GET', '/v1/services'],
  ['listServiceGroups', (a) => v1.listServiceGroups(a), 'GET', '/v1/service-groups'],
  ['getSlots', (a) => v1.getSlots(a, '2026-12-01', true), 'GET', '/v1/slots?date=2026-12-01&quote=true'],
  ['estimateQuote', (a) => v1.estimateQuote(a, { size: 20 }), 'POST', '/v1/quote/estimate', { size: 20 }],
  ['getBooking', (a) => v1.getBooking(a, 'b1'), 'GET', '/v1/bookings/b1'],
  [
    'bookingPrice',
    (a) => v1.bookingPrice(a, DRAFT, 'k1'),
    'POST',
    '/v1/bookings/price',
    { ...PAY_NOW_BODY, coupon_id: 'k1' },
  ],
  ['myPoints', (a) => v1.myPoints(a), 'GET', '/v1/me/points'],
  [
    'bookCovered',
    (a) => v1.bookCovered(a, DRAFT, 'k1'),
    'POST',
    '/v1/bookings',
    { ...PAY_NOW_BODY, coupon_id: 'k1', expected_total: 0 },
  ],
  [
    'startBookingCheckout',
    (a) => v1.startBookingCheckout(a, 'card', DRAFT, { couponId: 'k1', expectedTotal: 40000, points: 500 }),
    'POST',
    '/v1/checkouts',
    {
      kind: 'booking',
      method: 'card',
      booking: { ...PAY_NOW_BODY, coupon_id: 'k1' },
      expected_total: 40000,
      points: 500,
    },
  ],
  [
    'confirmCovered',
    (a) => v1.confirmCovered(a, 'b1', { expected_final_price: 5000, expected_quote_message_id: 'm1' }),
    'POST',
    '/v1/bookings/b1/deposit',
    { payment_method_id: null, expected_deposit: 0, expected_final_price: 5000, expected_quote_message_id: 'm1' },
  ],
  [
    'saveNotes',
    (a) => v1.saveNotes(a, 'b1', { entry: 'e', parking: 'p', other: '' }),
    'PUT',
    '/v1/bookings/b1/notes',
    { entry: 'e', parking: 'p', other: '' },
  ],
  [
    'submitReview',
    (a) => v1.submitReview(a, 'b1', { rating: 5, body: '좋아요', photos: [] }),
    'POST',
    '/v1/bookings/b1/review',
    { rating: 5, body: '좋아요', photos: [] },
  ],
  [
    'reportReview',
    (a) => v1.reportReview(a, 'b1', 'spam', ''),
    'POST',
    '/v1/reviews/b1/report',
    { reason: 'spam', note: '' },
  ],
  ['paymentMethods', (a) => v1.paymentMethods(a), 'GET', '/v1/payments/methods?gateways=tosspayments'],
  ['awaitingDeposits', (a) => v1.awaitingDeposits(a), 'GET', '/v1/checkouts?status=awaiting_deposit'],
  ['listThreads', (a) => v1.listThreads(a), 'GET', '/v1/chat/threads'],
  ['createThread', (a) => v1.createThread(a, 'other'), 'POST', '/v1/chat/threads', { topic: 'other' }],
  [
    'createThread+booking',
    (a) => v1.createThread(a, 'booking', 'b1'),
    'POST',
    '/v1/chat/threads',
    { topic: 'booking', booking_id: 'b1' },
  ],
  [
    'listMessages',
    (a) => v1.listMessages(a, 't1', '2026-11-26T00:00:00Z'),
    'GET',
    '/v1/chat/threads/t1/messages?limit=50&before=2026-11-26T00%3A00%3A00Z',
  ],
  [
    'sendText',
    (a) => v1.sendText(a, 't1', '안녕하세요'),
    'POST',
    '/v1/chat/threads/t1/messages',
    { kind: 'text', text: '안녕하세요' },
  ],
  ['sendPhoto', (a) => v1.sendPhoto(a, 't1', 'u'), 'POST', '/v1/chat/threads/t1/messages', { kind: 'photo', url: 'u' }],
  ['markThreadRead', (a) => v1.markThreadRead(a, 't1'), 'POST', '/v1/chat/threads/t1/read'],
  ['getBrand', (a) => v1.getBrand(a), 'GET', '/v1/brand'],
  ['getConfig', (a) => v1.getConfig(a), 'GET', '/v1/config'],
  ['listContent', (a) => v1.listContent(a, 'faq'), 'GET', '/v1/content?kind=faq'],
  ['cancellationPolicy', (a) => v1.cancellationPolicy(a), 'GET', '/v1/policy/cancellation'],
  ['publicReviews', (a) => v1.publicReviews(a), 'GET', '/v1/public/reviews?limit=20'],
  ['publicReviews+cursor', (a) => v1.publicReviews(a, 'c1'), 'GET', '/v1/public/reviews?limit=20&cursor=c1'],
  ['publicProof', (a) => v1.publicProof(a), 'GET', '/v1/public/proof'],
  [
    'reportClientError',
    (a) => v1.reportClientError(a, { message: 'm', app: 'android', version: '2.0.0' }),
    'POST',
    '/v1/client-errors',
    { message: 'm', app: 'android', version: '2.0.0' },
  ],
];

const pay = { final_price: 1, visit_date: '2026-12-01', start_hour: 9, note: '' };

const consoleRows: Row[] = [
  ['getSetupState', (a) => v1.getSetupState(a), 'GET', '/v1/setup'],
  [
    'redeemStaffCode',
    (a) => v1.redeemStaffCode(a, { phone: 'p', code: 'c', password: 'w' }),
    'POST',
    '/v1/auth/staff/code/redeem',
    { phone: 'p', code: 'c', password: 'w' },
  ],
  [
    'ownerReset',
    (a) => v1.ownerReset(a, { email: 'e', code: 'c', new_password: 'n' }),
    'POST',
    '/v1/auth/staff/owner-reset',
    { email: 'e', code: 'c', new_password: 'n' },
  ],
  ['getDashboard', (a) => v1.getDashboard(a), 'GET', '/v1/admin/dashboard'],
  ['getDashboardHome', (a) => v1.getDashboardHome(a), 'GET', '/v1/admin/dashboard?view=home'],
  ['adminThreads', (a) => v1.adminThreads(a, 'c2'), 'GET', '/v1/admin/threads?audience=customer&cursor=c2'],
  ['adminMessages', (a) => v1.adminMessages(a, 't1'), 'GET', '/v1/admin/threads/t1/messages?limit=50'],
  ['adminMarkRead', (a) => v1.adminMarkRead(a, 't1'), 'POST', '/v1/admin/threads/t1/read'],
  [
    'adminSendText',
    (a) => v1.adminSendText(a, 't1', 'x'),
    'POST',
    '/v1/admin/threads/t1/messages',
    { kind: 'text', text: 'x' },
  ],
  ['adminBookingQuotes', (a) => v1.adminBookingQuotes(a, 'b1'), 'GET', '/v1/admin/bookings/b1/quotes'],
  [
    'sendPaymentRequest',
    (a) => v1.sendPaymentRequest(a, 'b1', pay),
    'POST',
    '/v1/admin/bookings/b1/send-quote',
    { ...pay, quote_id: null, note: null },
  ],
  ['resendPaymentRequest', (a) => v1.resendPaymentRequest(a, 'b1'), 'POST', '/v1/admin/bookings/b1/resend-quote'],
  ['completeBooking', (a) => v1.completeBooking(a, 'b1'), 'POST', '/v1/admin/bookings/b1/status', { status: 3 }],
  ['adminServices', (a) => v1.adminServices(a), 'GET', '/v1/admin/services'],
  ['createService', (a) => v1.createService(a, { code: 'x' }), 'POST', '/v1/admin/services', { code: 'x' }],
  [
    'updateService',
    (a) => v1.updateService(a, 'sofa', { active: true }),
    'PUT',
    '/v1/admin/services/sofa',
    { active: true },
  ],
  ['adminServiceGroups', (a) => v1.adminServiceGroups(a), 'GET', '/v1/admin/service-groups'],
  [
    'updateServiceGroup',
    (a) => v1.updateServiceGroup(a, 'living', { active: false }),
    'PUT',
    '/v1/admin/service-groups/living',
    { active: false },
  ],
  ['getSlotCapacity', (a) => v1.getSlotCapacity(a), 'GET', '/v1/admin/slot-capacity'],
  [
    'putSlotCapacity',
    (a) =>
      v1.putSlotCapacity(a, [
        [9, 2],
        [10, null],
      ]),
    'PUT',
    '/v1/admin/slot-capacity',
    [
      [9, 2],
      [10, null],
    ],
  ],
  ['getCancelPolicy', (a) => v1.getCancelPolicy(a), 'GET', '/v1/policy/cancellation'],
  ['putCancelPolicy', (a) => v1.putCancelPolicy(a, { tiers: [] }), 'PUT', '/v1/admin/cancel-policy', { tiers: [] }],
  ['getPricingRule', (a) => v1.getPricingRule(a, 'quote-formula'), 'GET', '/v1/admin/quote-formula'],
  [
    'putPricingRule',
    (a) => v1.putPricingRule(a, 'peak-pricing', { on: true }),
    'PUT',
    '/v1/admin/peak-pricing',
    { on: true },
  ],
  ['adminContent', (a) => v1.adminContent(a), 'GET', '/v1/admin/content'],
  ['createContent', (a) => v1.createContent(a, { kind: 'banner' }), 'POST', '/v1/admin/content', { kind: 'banner' }],
  [
    'updateContent',
    (a) => v1.updateContent(a, 'c1', { active: false }),
    'PUT',
    '/v1/admin/content/c1',
    { active: false },
  ],
  ['deleteContent', (a) => v1.deleteContent(a, 'c1'), 'DELETE', '/v1/admin/content/c1'],
  [
    'issueCoupons',
    (a) => v1.issueCoupons(a, { name: 'n', amount: 5000, service_code: null, phones: [], all_customers: true }),
    'POST',
    '/v1/admin/coupons',
    { name: 'n', amount: 5000, service_code: null, phones: [], all_customers: true },
  ],
  ['adminCustomers', (a) => v1.adminCustomers(a, '김'), 'GET', '/v1/admin/customers?q=%EA%B9%80'],
  ['staffList', (a) => v1.staffList(a), 'GET', '/v1/admin/staff'],
  [
    'inviteStaff',
    (a) => v1.inviteStaff(a, { name: 'n', email: 'e', phone: 'p', role: 'consultant', channel: 'copy' }),
    'POST',
    '/v1/admin/staff/invite',
    { name: 'n', email: 'e', phone: 'p', role: 'consultant', channel: 'copy' },
  ],
  [
    'resetStaffPassword',
    (a) => v1.resetStaffPassword(a, 's1', { channel: 'sms' }),
    'POST',
    '/v1/admin/staff/s1/password-reset',
    { channel: 'sms' },
  ],
  ['setStaffActive', (a) => v1.setStaffActive(a, 's1', false), 'POST', '/v1/admin/staff/s1/active', { active: false }],
  ['staffAccess', (a) => v1.staffAccess(a, 's/1'), 'GET', '/v1/admin/staff/s%2F1/access'],
  ['issueTempPassword', (a) => v1.issueTempPassword(a, 's1'), 'POST', '/v1/admin/staff/s1/temp-password'],
  ['revokeStaffSessions', (a) => v1.revokeStaffSessions(a, 's1'), 'POST', '/v1/admin/staff/s1/sessions/revoke'],
  ['unlockStaff', (a) => v1.unlockStaff(a, 's1'), 'POST', '/v1/admin/staff/s1/unlock'],
  ['setStaffRole', (a) => v1.setStaffRole(a, 's1', 'admin'), 'PUT', '/v1/admin/staff/s1/role', { role: 'admin' }],
  ['resetStaffMfa', (a) => v1.resetStaffMfa(a, 's1'), 'POST', '/v1/admin/staff/s1/mfa/reset'],
  ['breachTest', (a) => breachTest(a), 'POST', '/v1/admin/access/breach-test'],
  ['customerWebCheck', (a) => customerWebCheck(a), 'POST', '/v1/admin/customer-web/check'],
  [
    'changeTempPassword',
    (a) => v1.changeTempPassword(a, 'ct', 'new password 1234'),
    'POST',
    '/v1/auth/staff/password/change',
    { change_token: 'ct', new_password: 'new password 1234' },
  ],
  ['myAccount', (a) => v1.myAccount(a), 'GET', '/v1/admin/me/account'],
  [
    'changePassword',
    (a) => v1.changePassword(a, 'old', 'new'),
    'POST',
    '/v1/admin/me/password',
    { current_password: 'old', new_password: 'new' },
  ],
  ['setAlertPhone', (a) => v1.setAlertPhone(a, '010'), 'PUT', '/v1/admin/me/alert-phone', { phone: '010' }],
  ['signOutEverywhere', (a) => v1.signOutEverywhere(a), 'POST', '/v1/admin/me/sign-out-all'],
  [
    'transferOwner',
    (a) => v1.transferOwner(a, 's2', 'b@x.kr'),
    'POST',
    '/v1/admin/owner/transfer',
    { to: 's2', confirm: 'b@x.kr' },
  ],
  ['adminSetup', (a) => v1.adminSetup(a), 'GET', '/v1/admin/setup'],
  [
    'saveBusiness',
    (a) => v1.saveBusiness(a, { name: '우집사' }),
    'PUT',
    '/v1/admin/setup/business',
    { name: '우집사' },
  ],
  [
    'saveIntegration',
    (a) => v1.saveIntegration(a, 'tosspayments', { client_key: 'test_ck' }),
    'PUT',
    '/v1/admin/setup/tosspayments',
    { client_key: 'test_ck' },
  ],
  ['testIntegration', (a) => v1.testIntegration(a, 'tosspayments'), 'POST', '/v1/admin/setup/tosspayments/test'],
  ['unlockIntegration', (a) => v1.unlockIntegration(a, 'tosspayments'), 'POST', '/v1/admin/setup/tosspayments/unlock'],
  ['lockIntegration', (a) => v1.lockIntegration(a, 'tosspayments'), 'POST', '/v1/admin/setup/tosspayments/lock'],
  ['disconnectIntegration', (a) => v1.disconnectIntegration(a, 'solapi'), 'DELETE', '/v1/admin/setup/solapi'],
  ['adminPaymentMethods', (a) => v1.adminPaymentMethods(a), 'GET', '/v1/admin/payment-methods'],
  [
    'putPaymentMethods',
    (a) => v1.putPaymentMethods(a, { card: true }),
    'PUT',
    '/v1/admin/payment-methods',
    { card: true },
  ],
  ['putReviewAccount', (a) => v1.putReviewAccount(a, { phone: 'p' }), 'PUT', '/v1/admin/setup/review', { phone: 'p' }],
  ['deleteReviewAccount', (a) => v1.deleteReviewAccount(a), 'DELETE', '/v1/admin/setup/review'],
  ['getSettings', (a) => v1.getSettings(a, 'business'), 'GET', '/v1/admin/settings/business'],
  ['putSettings', (a) => v1.putSettings(a, 'quality', { x: 1 }), 'PUT', '/v1/admin/settings/quality', { x: 1 }],
  ['notifyTemplates', (a) => v1.notifyTemplates(a), 'GET', '/v1/admin/notify-templates'],
  [
    'putNotifyTemplate',
    (a) => v1.putNotifyTemplate(a, 'quote', 'ko', { title: 't', body: 'b' }),
    'PUT',
    '/v1/admin/notify-templates/quote/ko',
    { title: 't', body: 'b' },
  ],
  [
    'previewNotifyTemplate',
    (a) => v1.previewNotifyTemplate(a, { kind: 'k', locale: 'ko', title: 't', body: 'b' }),
    'POST',
    '/v1/admin/notify-templates/preview',
    { kind: 'k', locale: 'ko', title: 't', body: 'b' },
  ],
  [
    'resetNotifyTemplate',
    (a) => v1.resetNotifyTemplate(a, 'quote', 'ko'),
    'DELETE',
    '/v1/admin/notify-templates/quote/ko',
  ],
  ['smsTemplates', (a) => v1.smsTemplates(a), 'GET', '/v1/admin/sms-templates'],
  [
    'putSmsTemplate',
    (a) => v1.putSmsTemplate(a, 'complete', { title: 't', body: 'b' }),
    'PUT',
    '/v1/admin/sms-templates/complete',
    { title: 't', body: 'b' },
  ],
  ['bookingSms', (a) => v1.bookingSms(a, 'b1'), 'GET', '/v1/admin/bookings/b1/sms'],
  [
    'previewBookingSms',
    (a) => v1.previewBookingSms(a, 'b1', 'visit_guide'),
    'GET',
    '/v1/admin/bookings/b1/sms/visit_guide',
  ],
  ['sendBookingSms', (a) => v1.sendBookingSms(a, 'b1', 'visit_guide'), 'POST', '/v1/admin/bookings/b1/sms/visit_guide'],
  ['opsStatus', (a) => v1.opsStatus(a), 'GET', '/v1/admin/ops/status'],
  ['getOpsAlerts', (a) => v1.getOpsAlerts(a), 'GET', '/v1/admin/ops/alerts'],
  ['putOpsAlerts', (a) => v1.putOpsAlerts(a, { quiet: [] }), 'PUT', '/v1/admin/ops/alerts', { quiet: [] }],
  ['getAdminConfig', (a) => v1.getAdminConfig(a), 'GET', '/v1/admin/config'],
  [
    'putAdminConfig',
    (a) => v1.putAdminConfig(a, { maintenance: { on: false } }),
    'PUT',
    '/v1/admin/config',
    { maintenance: { on: false } },
  ],
  ['clientErrors', (a) => v1.clientErrors(a), 'GET', '/v1/admin/client-errors?limit=50'],
  ['auditLog', (a) => v1.auditLog(a, { action: 'booking.' }), 'GET', '/v1/admin/audit?action=booking.'],
  ['privacyRequests', (a) => v1.privacyRequests(a), 'GET', '/v1/admin/privacy/requests'],
  [
    'privacyCustomer',
    (a) => v1.privacyCustomer(a, '01012345678'),
    'GET',
    '/v1/admin/privacy/customers?phone=01012345678',
  ],
  [
    'privacyDelete',
    (a) => v1.privacyDelete(a, 'u1', '01012345678'),
    'POST',
    '/v1/admin/privacy/customers/u1/delete',
    { phone: '01012345678' },
  ],
  ['adminReviews', (a) => v1.adminReviews(a), 'GET', '/v1/admin/reviews'],
  ['setReviewHidden', (a) => v1.setReviewHidden(a, 'b1', true), 'PUT', '/v1/admin/reviews/b1', { hidden: true }],
  ['sendDepositLink', (a) => v1.sendDepositLink(a, 'b1'), 'POST', '/v1/admin/bookings/b1/deposit-link'],
  [
    'confirmDeposit',
    (a) => v1.confirmDeposit(a, 'b1', '홍길동'),
    'POST',
    '/v1/admin/bookings/b1/deposit-confirm',
    { depositor_name: '홍길동' },
  ],
  [
    'requestManualRefund',
    (a) => v1.requestManualRefund(a, 'b1', { amount: 1, bank: '국민', account_number: '110', holder: '홍' }),
    'POST',
    '/v1/admin/bookings/b1/manual-refund',
    { amount: 1, bank: '국민', account_number: '110', holder: '홍' },
  ],
  ['manualRefundAccount', (a) => v1.manualRefundAccount(a, 'r1'), 'GET', '/v1/admin/refund-requests/r1/account'],
  [
    'markRefundTransferred',
    (a) => v1.markRefundTransferred(a, 'r1'),
    'POST',
    '/v1/admin/refund-requests/r1/transferred',
  ],
  ['adminPros', (a) => v1.adminPros(a), 'GET', '/v1/admin/pros'],
  ['payoutAccounts', (a) => v1.payoutAccounts(a), 'GET', '/v1/admin/payout-accounts?state=pending'],
  [
    'changePayoutAccount',
    (a) => v1.changePayoutAccount(a, 'p1', { bank: '신한', account_number: '110', holder: '이' }),
    'PUT',
    '/v1/admin/payout-accounts/p1',
    { bank: '신한', account_number: '110', holder: '이' },
  ],
  [
    'approvePayoutAccount',
    (a) => v1.approvePayoutAccount(a, 'p1', '2026-12-01T00:00:00Z'),
    'POST',
    '/v1/admin/payout-accounts/p1/approve',
    { changed_at: '2026-12-01T00:00:00Z' },
  ],
  [
    'officeTeamStats',
    (a) => v1.officeTeamStats(a, '2026-12-01', '2026-12-31'),
    'GET',
    '/v1/admin/team-stats?from=2026-12-01&to=2026-12-31',
  ],
  ['crewThreads', (a) => v1.crewThreads(a), 'GET', '/v1/admin/crew-threads'],
  ['crewNotices', (a) => v1.crewNotices(a), 'GET', '/v1/admin/crew-notices'],
  [
    'createCrewNotice',
    (a) => v1.createCrewNotice(a, { audience: 'leaders', title: 't', body: 'b', pinned: true }),
    'POST',
    '/v1/admin/crew-notices',
    { audience: 'leaders', title: 't', body: 'b', pinned: true },
  ],
  [
    'updateCrewNotice',
    (a) => v1.updateCrewNotice(a, 7, { audience: 'all', title: 't', body: 'b', pinned: false, active: false }),
    'PUT',
    '/v1/admin/crew-notices/7',
    { audience: 'all', title: 't', body: 'b', pinned: false, active: false },
  ],
  ['deleteCrewNotice', (a) => v1.deleteCrewNotice(a, 7), 'DELETE', '/v1/admin/crew-notices/7'],
  ['vaultItems', (a) => v1.vaultItems(a), 'GET', '/v1/staff/vault/items'],
  ['revealVaultItem', (a) => v1.revealVaultItem(a, 'v/1'), 'POST', '/v1/staff/vault/items/v%2F1/reveal'],
  ['copyVaultItem', (a) => v1.copyVaultItem(a, 'v1'), 'POST', '/v1/staff/vault/items/v1/copy'],
  ['vaultTotp', (a) => v1.vaultTotp(a, 'v1'), 'GET', '/v1/staff/vault/items/v1/totp'],
  [
    'createVaultItem',
    (a) => v1.createVaultItem(a, { kind: 'login', title: 't', username: 'u', secret: 's' }),
    'POST',
    '/v1/admin/vault/items',
    { kind: 'login', title: 't', username: 'u', secret: 's' },
  ],
  [
    'updateVaultItem',
    (a) => v1.updateVaultItem(a, 'v1', { title: 't' }),
    'PUT',
    '/v1/admin/vault/items/v1',
    { title: 't' },
  ],
  ['deleteVaultItem', (a) => v1.deleteVaultItem(a, 'v1'), 'DELETE', '/v1/admin/vault/items/v1'],
  [
    'setVaultShares',
    (a) => v1.setVaultShares(a, 'v1', [{ scope: 'role', ref: 'staff' }]),
    'PUT',
    '/v1/admin/vault/items/v1/shares',
    { shares: [{ scope: 'role', ref: 'staff' }] },
  ],
  ['rotateVaultKeys', (a) => v1.rotateVaultKeys(a), 'POST', '/v1/admin/vault/rotate'],
  ['teamVaultItems', (a) => v1.teamVaultItems(a), 'GET', '/v1/team/vault/items'],
  ['teamRevealVaultItem', (a) => v1.teamRevealVaultItem(a, 'v1'), 'POST', '/v1/team/vault/items/v1/reveal'],
  // M10.2 sign-in choices
  ['mySignIn', (a) => v1.mySignIn(a), 'GET', '/v1/admin/me/sign-in'],
  ['setSignInPreferred', (a) => v1.setSignInPreferred(a, null), 'PUT', '/v1/admin/me/sign-in', { preferred: null }],
  [
    'registerStaffDevice',
    (a) => v1.registerStaffDevice(a, { platform: 'ios', unlock_kind: 'pin', refresh_token: 'rt' }),
    'POST',
    '/v1/staff/devices',
    { platform: 'ios', unlock_kind: 'pin', refresh_token: 'rt' },
  ],
  ['forgetStaffDevice', (a) => v1.forgetStaffDevice(a, 'd/1'), 'DELETE', '/v1/staff/devices/d%2F1'],
  ['accessPolicy', (a) => v1.accessPolicy(a), 'GET', '/v1/admin/access/policy'],
  ['staffDevices', (a) => v1.staffDevices(a, 's1'), 'GET', '/v1/admin/staff/s1/devices'],
  ['revokeStaffDevice', (a) => v1.revokeStaffDevice(a, 's1', 'd1'), 'POST', '/v1/admin/staff/s1/devices/d1/revoke'],
  ['accessReview', (a) => v1.accessReview(a), 'GET', '/v1/admin/access/review'],
  ['stalePreview', (a) => v1.stalePreview(a), 'GET', '/v1/admin/access/stale-preview'],
  ['stalePreview days', (a) => v1.stalePreview(a, 30), 'GET', '/v1/admin/access/stale-preview?days=30'],
  ['cutoverSignOffs', (a) => v1.cutoverSignOffs(a), 'GET', '/v1/admin/cutover/sign-off'],
  [
    'signOffCutover',
    (a) => v1.signOffCutover(a, 'cleanus', 'b1', 'h1'),
    'POST',
    '/v1/admin/cutover/cleanus/sign-off',
    { batch_id: 'b1', report_hash: 'h1' },
  ],
  ['adminShowcase', (a) => v1.adminShowcase(a), 'GET', '/v1/admin/showcase'],
  [
    'createShowcase',
    (a) =>
      v1.createShowcase(a, { before_url: 'b', after_url: 'a', caption_ko: '거실', caption_en: 'Living', shown: true }),
    'POST',
    '/v1/admin/showcase',
    { before_url: 'b', after_url: 'a', caption_ko: '거실', caption_en: 'Living', shown: true },
  ],
  [
    'updateShowcase',
    (a) => v1.updateShowcase(a, 'p1', { caption_ko: '', caption_en: '', shown: false }),
    'PUT',
    '/v1/admin/showcase/p1',
    { caption_ko: '', caption_en: '', shown: false },
  ],
  ['deleteShowcase', (a) => v1.deleteShowcase(a, 'p1'), 'DELETE', '/v1/admin/showcase/p1'],
  [
    'requestPasswordLink',
    (a) => v1.requestPasswordLink(a, 'a@b.c'),
    'POST',
    '/v1/auth/staff/password-link',
    { email: 'a@b.c' },
  ],
  [
    'redeemPasswordLink',
    (a) => v1.redeemPasswordLink(a, 't1', 'pw'),
    'POST',
    '/v1/auth/staff/password-link/redeem',
    { token: 't1', password: 'pw' },
  ],
  ['getAutoRefund', (a) => v1.getAutoRefund(a), 'GET', '/v1/admin/cancel-policy/auto-refund'],
  ['putAutoRefund', (a) => v1.putAutoRefund(a, true), 'PUT', '/v1/admin/cancel-policy/auto-refund', { on: true }],
  ['couponKinds', (a) => v1.couponKinds(a), 'GET', '/v1/admin/coupon-kinds'],
  ['createCouponKind', (a) => v1.createCouponKind(a, KIND), 'POST', '/v1/admin/coupon-kinds', KIND],
  ['updateCouponKind', (a) => v1.updateCouponKind(a, 'k/1', KIND), 'PUT', '/v1/admin/coupon-kinds/k%2F1', KIND],
  ['sampleDataCount', (a) => v1.sampleDataCount(a), 'GET', '/v1/admin/sample-data'],
  ['clearSampleData', (a) => v1.clearSampleData(a), 'POST', '/v1/admin/sample-data/clear', { confirm: true }],
  ['deleteStaff', (a) => v1.deleteStaff(a, 's1'), 'DELETE', '/v1/admin/staff/s1'],
  [
    'financeExpiredRequests',
    (a) => v1.financeExpiredRequests(a, { period: 'month' }),
    'GET',
    '/v1/admin/finance/expired-requests?period=month',
  ],
  ['financeTaxMonths', (a) => v1.financeTaxMonths(a), 'GET', '/v1/admin/finance/tax-months'],
  ['serviceAreas', (a) => v1.serviceAreas(a), 'GET', '/v1/admin/service-areas'],
  [
    'saveServiceAreas',
    (a) => v1.saveServiceAreas(a, [{ code: null, district: '46170', name: '나주시', name_en: null, active: true }]),
    'PUT',
    '/v1/admin/service-areas',
    { items: [{ code: null, district: '46170', name: '나주시', name_en: null, active: true }] },
  ],
];

const fieldRows: Row[] = [
  ['jobField', (a) => v1.jobField(a, 'b1'), 'GET', '/v1/team/jobs/b1/field'],
  [
    'addJobPhotos',
    (a) => v1.addJobPhotos(a, 'b1', 'before', ['/files/x.jpg']),
    'POST',
    '/v1/team/jobs/b1/photos',
    { side: 'before', photos: ['/files/x.jpg'] },
  ],
  ['removeJobPhoto', (a) => v1.removeJobPhoto(a, 'b1', 'x.jpg'), 'DELETE', '/v1/team/jobs/b1/photos/x.jpg'],
  [
    'signInspection',
    (a) => v1.signInspection(a, 'b1', '/files/s.png', '김고객'),
    'PUT',
    '/v1/team/jobs/b1/inspection',
    { photo: '/files/s.png', signer_name: '김고객' },
  ],
  [
    'setJobExtra',
    (a) => v1.setJobExtra(a, 'b1', 30000, '베란다'),
    'PUT',
    '/v1/team/jobs/b1/extra',
    { amount: 30000, note: '베란다' },
  ],
  ['visitGuidePreview', (a) => v1.visitGuidePreview(a, 'b1'), 'GET', '/v1/team/jobs/b1/visit-guide'],
  [
    'sendVisitGuide',
    (a) => v1.sendVisitGuide(a, 'b1', 'device'),
    'POST',
    '/v1/team/jobs/b1/visit-guide',
    { via: 'device' },
  ],
  ['balancePreview', (a) => v1.balancePreview(a, 'b1'), 'GET', '/v1/team/jobs/b1/balance-request'],
  [
    'requestBalance',
    (a) => v1.requestBalance(a, 'b1', 'leader'),
    'POST',
    '/v1/team/jobs/b1/balance-request',
    { collect: 'leader' },
  ],
  ['settleDay', (a) => v1.settleDay(a, '2026-12-01'), 'GET', '/v1/team/settle?date=2026-12-01'],
  [
    'submitSettle',
    (a) => v1.submitSettle(a, '2026-12-01', [{ booking_id: 'b1', collect: 'office' }]),
    'POST',
    '/v1/team/settle',
    { date: '2026-12-01', items: [{ booking_id: 'b1', collect: 'office' }] },
  ],
  ['bookingField', (a) => v1.bookingField(a, 'b1'), 'GET', '/v1/admin/bookings/b1/field'],
  [
    'correctExtra',
    (a) => v1.correctExtra(a, 'b1', 1000, 'x'),
    'PUT',
    '/v1/admin/bookings/b1/extra',
    { amount: 1000, note: 'x' },
  ],
  ['fieldSettles', (a) => v1.fieldSettles(a, '2026-12-01'), 'GET', '/v1/admin/field-settles?date=2026-12-01'],
  [
    'approveFieldSettle',
    (a) => v1.approveFieldSettle(a, 'p1', '2026-12-01'),
    'POST',
    '/v1/admin/field-settles/approve',
    { pro_id: 'p1', date: '2026-12-01' },
  ],
  [
    'undoFieldSettle',
    (a) => v1.undoFieldSettle(a, 'p1', '2026-12-01'),
    'POST',
    '/v1/admin/field-settles/undo',
    { pro_id: 'p1', date: '2026-12-01' },
  ],
];

const PAGED = new Set([
  'publicReviews',
  'publicReviews+cursor',
  'listNotifications',
  'listThreads',
  'adminThreads',
  'adminCustomers',
  'auditLog',
]);
const BOOKING = {
  id: 'b1',
  number: 'U',
  service_code: 's',
  status: 0,
  visit_date: 'd',
  start_hour: 9,
  created_at: 'c',
};

const ANSWERS: Record<string, unknown> = {
  bookingPrice: { list_price: 45000, multi_discount: 0, discount: 5000, total: 40000 },
  myPoints: { enabled: true, balance: 1000, max_use_bps: 1000 },
  startBookingCheckout: {
    id: 'ck1',
    amount: 39500,
    total: 40000,
    points: 500,
    order_name: '청소 예약',
    method: 'card',
    gateway: 'tosspayments',
    channel_key: '',
  },
};

describe.each([
  ['customer', customer],
  ['console', consoleRows],
  ['field', fieldRows],
] as const)('%s calls', (_app, rows) => {
  // One object per row: a row without a body must not make jest pass `done` as the fifth argument.
  it.each(rows.map((row) => ({ name: row[0], row })))('$name', async ({ row: [name, run, method, path, body] }) => {
    const { api, calls } = fakeApi(() => ({
      body: PAGED.has(name)
        ? []
        : name === 'getBooking'
          ? BOOKING
          : name === 'confirmCovered' || name === 'bookCovered'
            ? { ...BOOKING, status: 1 }
            : (ANSWERS[name] ?? {}),
    }));
    await run(api);
    expect(calls).toHaveLength(1);
    const c = calls[0];
    expect(`${c?.method} ${c?.path}${c?.query}`).toBe(`${method} ${path}`);
    expect(c?.body).toEqual(body);
  });
});

it('accepts a covered payment only when the booking came back confirmed', async () => {
  const seen = { expected_final_price: 5000, expected_quote_message_id: 'm1' };
  const open = fakeApi(() => ({ body: BOOKING }));
  await expect(v1.confirmCovered(open.api, 'b1', seen)).rejects.toMatchObject({ code: 'bad_response' });
  const done = fakeApi(() => ({ body: { ...BOOKING, status: 1 } }));
  await expect(v1.confirmCovered(done.api, 'b1', seen)).resolves.toMatchObject({ status: 1 });
  expect(done.calls[0]?.headers.get('Idempotency-Key')).toBeTruthy();
});

it('uploads a photo through the shared upload', async () => {
  const { api, calls } = fakeApi(() => ({ body: { url: 'u' } }));
  await expect(v1.uploadPhoto(api, new Blob(['x']))).resolves.toBe('u');
  expect(calls[0]?.path).toBe('/v1/uploads');
});

it('unwraps the admin service groups from their {groups} envelope', async () => {
  const group = { code: 'living', services: ['sofa'] };
  const { api } = fakeApi(() => ({ body: { groups: [group] } }));
  await expect(v1.adminServiceGroups(api)).resolves.toEqual([group]);
});
