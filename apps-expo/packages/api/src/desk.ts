// Console calls ported from the previous console (M5.2c): regular cleaning subscriptions and the renewal calendar
// (갱신 일정). Every route is admin-only on the server, which audits each change.

import type { Api } from './client';
import { call } from './http';

const id = encodeURIComponent;

export type SubStatus = 'active' | 'paused' | 'cancelled';

/** One subscription as GET /v1/admin/subscriptions lists it (fields the console reads). */
export interface AdminSubscription {
  id: string;
  service_code: string;
  cadence_weeks: number;
  /** 0 = Monday … 6 = Sunday. */
  weekday: number;
  start_hour: number;
  status: SubStatus;
}

/** Cadence, weekday and start hour; the server keeps tomorrow's visit and re-plans the later ones. */
export type SubSchedule = Pick<AdminSubscription, 'cadence_weeks' | 'weekday' | 'start_hour'>;

export const adminSubscriptions = (api: Api, status?: SubStatus | null) =>
  call<AdminSubscription[]>(api, 'GET', '/v1/admin/subscriptions', { query: { status } });
export const adminSubscriptionToggle = (api: Api, subId: string, action: 'pause' | 'resume') =>
  call<AdminSubscription>(api, 'POST', `/v1/admin/subscriptions/${id(subId)}/${action}`);
export const adminSubscriptionEdit = (api: Api, subId: string, body: SubSchedule) =>
  call<AdminSubscription>(api, 'PUT', `/v1/admin/subscriptions/${id(subId)}`, { body });

/** A renewal date; `keys_test` is the server's own row (last upload test + 1 year) and cannot be edited. */
export interface Renewal {
  id: string;
  kind: string;
  name: string;
  due_on: string;
  days_left: number;
}
export type RenewalInput = Pick<Renewal, 'kind' | 'name' | 'due_on'>;

export const adminRenewals = (api: Api) =>
  call<{ today: string; items: Renewal[]; kinds: string[] }>(api, 'GET', '/v1/admin/renewals');
export const adminRenewalCreate = (api: Api, body: RenewalInput) =>
  call<{ id: string }>(api, 'POST', '/v1/admin/renewals', { body, idempotent: true });
export const adminRenewalUpdate = (api: Api, renewalId: string, body: RenewalInput) =>
  call<{ id: string }>(api, 'PUT', `/v1/admin/renewals/${id(renewalId)}`, { body });
export const adminRenewalDelete = (api: Api, renewalId: string) =>
  call(api, 'DELETE', `/v1/admin/renewals/${id(renewalId)}`);
