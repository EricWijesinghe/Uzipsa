// 재무 and 세무 calls (M5.2b, port of the Flutter finance screen): admin only. Every export is step-up and answers CSV
// bytes; the reports and the tax-invoice queue answer JSON. Money is integer won.

import type { Api } from './client';
import { call, download, type Query } from './http';
import type { Json } from './v1';

const id = encodeURIComponent;

/** `{from, to, gross, net_revenue, platform_fee, vat_estimate, avg_order_value, cancellation_bps, payouts: {paid, pending, held}, payment_methods: [{method, count, amount}], recurring: {mrr, churn_bps, active, recognized}}`. */
export const financeSummary = (api: Api, period: Query) =>
  call<Json>(api, 'GET', '/v1/admin/finance/summary', { query: period });
/** `[{key, gross, net_revenue, platform_fee, payouts: {paid, …}, …}]`, one row per bucket. */
export const financeSeries = (api: Api, grain: Query) =>
  call<Json[]>(api, 'GET', '/v1/admin/finance/series', { query: grain });
/** `[{pro_id, name, team_name, jobs, settled_gross, fee, net, paid, pending, held}]`, largest first. */
export const financePartners = (api: Api, period: Query) =>
  call<Json[]>(api, 'GET', '/v1/admin/finance/partners', { query: period });
/** `[{service_code, gross, …}]`. */
export const financeServices = (api: Api, period: Query) =>
  call<Json[]>(api, 'GET', '/v1/admin/finance/services', { query: period });

/** Step-up. `kind`: ledger | settlements | monthly | withholding | tax-invoices (marks those rows exported) | vat (year, quarter). */
export const financeExport = (api: Api, kind: string, query: Query) =>
  download(api, 'GET', `/v1/admin/finance/export/${kind}`, { query });
/** Step-up. The already-exported tax-invoice rows again, for a lost file; the server wants `confirm=true`. */
export const reExportTaxInvoices = (api: Api, period: Query) =>
  download(api, 'POST', '/v1/admin/finance/export/tax-invoices/re-export', { query: { ...period, confirm: 'true' } });

/** Requested and issued tax invoices created in the period: `[{id, company_name, business_number, state, approval_number, issued_on, …}]`. */
export const taxInvoices = (api: Api, period: Query) =>
  call<Json[]>(api, 'GET', '/v1/admin/finance/tax-invoices', { query: period });
/** 홈택스 issued it: 409 `not_requested` once it is no longer queued. */
export const markTaxInvoiceIssued = (api: Api, invoiceId: string, approvalNumber: string, issuedOn: string) =>
  call<Json>(api, 'POST', `/v1/admin/finance/tax-invoices/${id(invoiceId)}/issued`, {
    body: { approval_number: approvalNumber, issued_on: issuedOn },
  });

/** x03 결제 요청 만료: `{from, to, count}` for the period. */
export const financeExpiredRequests = (api: Api, period: Query) =>
  call<{ count: number }>(api, 'GET', '/v1/admin/finance/expired-requests', { query: period });
/** x03a one month of the tax table, newest first. */
export interface TaxMonth {
  month: string;
  taxable: number;
  supply: number;
  vat: number;
  card: number;
  transfer: number;
  other: number;
  refunds: number;
  cash_receipts: number;
}
export const financeTaxMonths = (api: Api) => call<{ months: TaxMonth[] }>(api, 'GET', '/v1/admin/finance/tax-months');
