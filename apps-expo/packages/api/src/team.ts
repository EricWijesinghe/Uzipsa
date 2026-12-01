// Team app calls (M3.1): phone sign-in with device binding, the leader's jobs, the worker's record, and devices.
// The server masks every field by role and time (TeamRoutes); the app shows what it gets and caches no door code.

import { z } from 'zod';

import type { Api } from './client';
import { ApiError } from './errors';
import { call } from './http';
import { randomKey } from './idempotency';
import type { KeyStore } from './session';
import type { ChatMessage, ChatThread } from './v1';

const id = encodeURIComponent;

/** Where the install id lives (secure storage); it names this phone in the office's approval list. */
export const TEAM_DEVICE_KEY = 'team.device';

/**
 * The install id, made once. Not a secret (sessions are bound to it on the server through the refresh family), so
 * randomKey's fallback is enough where the runtime has no WebCrypto.
 */
export async function teamDeviceId(store: KeyStore): Promise<string> {
  const known = await store.get(TEAM_DEVICE_KEY);
  if (known) return known;
  const fresh = `t${randomKey()}`;
  await store.set(TEAM_DEVICE_KEY, fresh);
  return fresh;
}

export type TeamSignIn = { status: 'signed_in' } | { status: 'pending'; claimToken: string; requestId: string };

const pendingAnswer = z.object({
  status: z.literal('pending'),
  claim_token: z.string().min(1),
  request_id: z.string().min(1),
});

/** Checks a sign-in answer: tokens are stored (signed in), or the new phone waits for approval. */
async function settle(api: Api, res: Response): Promise<TeamSignIn | 'waiting'> {
  const body: unknown = await res.json().catch(() => undefined);
  if (!res.ok) throw ApiError.from(res.status, body);
  if (res.status === 202) {
    const p = pendingAnswer.safeParse(body);
    return p.success ? { status: 'pending', claimToken: p.data.claim_token, requestId: p.data.request_id } : 'waiting';
  }
  await api.session.save(api.parseTokens(body, res.status));
  return { status: 'signed_in' };
}

const post = (api: Api, path: string, body: unknown) =>
  api.request(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });

/** Exchanges the SMS code for a session on this phone, or a claim token while another phone holds the sign-in. */
export async function teamVerify(
  api: Api,
  input: { phone: string; code: string; deviceId: string; deviceLabel: string },
): Promise<TeamSignIn> {
  const r = await settle(
    api,
    await post(api, '/v1/team/auth/verify', {
      phone: input.phone,
      code: input.code,
      device_id: input.deviceId,
      device_label: input.deviceLabel,
    }),
  );
  if (r === 'waiting') throw new ApiError(202, 'bad_response');
  return r;
}

/** Asks whether the waiting phone was approved: true once signed in, false while it still waits. */
export async function teamClaim(api: Api, claimToken: string): Promise<boolean> {
  const r = await settle(api, await post(api, '/v1/team/auth/claim', { claim_token: claimToken }));
  return r !== 'waiting' && r.status === 'signed_in';
}

/** A job as the leader sees it: the customer only inside the visit window (`customer_open`), payment as status only. */
export interface TeamJob {
  id: string;
  number: string;
  service_code: string;
  visit_date: string;
  start_hour: number;
  minutes?: number | null;
  status: number;
  district_code?: string | null;
  balance_paid?: boolean | null;
  checked_in_at?: string | null;
  completed_at?: string | null;
  entry_code_set: boolean;
  customer_open: boolean;
  customer_name: string;
  customer_phone: string | null;
  address: { road_address?: string; detail?: string; size_pyeong?: number } | null;
  visit_notes: Record<string, unknown> | null;
}

export const teamJobs = (api: Api, from: string, to: string) =>
  call<TeamJob[]>(api, 'GET', '/v1/team/jobs', { query: { from, to } });
export const teamJob = (api: Api, jobId: string) => call<TeamJob>(api, 'GET', `/v1/team/jobs/${id(jobId)}`);
/** The door code, visit day only (audited); keep it in screen state, never in a cache. */
export const teamEntryCode = (api: Api, jobId: string) =>
  call<{ entry_code: string | null }>(api, 'GET', `/v1/team/jobs/${id(jobId)}/entry-code`);

export interface TeamWorker {
  id: string;
  name: string;
  phone: string;
  approved: boolean;
}
export const teamWorkerMe = (api: Api) => call<TeamWorker>(api, 'GET', '/v1/team/worker/me');

export type TeamActor = 'team_leader' | 'worker' | string;
export const myCapabilities = (api: Api) =>
  call<{ actor: TeamActor; capabilities: Record<string, { level: string }> }>(api, 'GET', '/v1/me/capabilities');

export interface TeamDevice {
  id: string;
  label: string;
  status: 'active' | 'pending';
  approved_via: string | null;
  created_at: string;
  approved_at: string | null;
}
export const teamDevices = (api: Api) => call<TeamDevice[]>(api, 'GET', '/v1/team/devices');
/** Moves the sign-in to the waiting phone; this phone is signed out at its next refresh. */
export const approveTeamDevice = (api: Api, requestId: string) =>
  call(api, 'POST', `/v1/team/devices/${id(requestId)}/approve`, { body: {} });

// ---- M3.5: own stats, the crew chat with the office, and office notices ----
/** A team leader's numbers over visit dates; the rates are null while nothing was measured. */
export interface TeamStats {
  from: string;
  to: string;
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
/** At most 62 days. */
export const teamStats = (api: Api, from: string, to: string) =>
  call<TeamStats>(api, 'GET', '/v1/team/stats', { query: { from, to } });

/** A worker's days and the pay of accepted days up to today. */
export interface WorkerStats {
  from: string;
  to: string;
  days_offered: number;
  days_accepted: number;
  days_rejected: number;
  days_pending: number;
  days_worked: number;
  pay: number;
  /** Worked days whose wage the office has not set yet. */
  days_wage_unset: number;
}
export const workerStats = (api: Api, from: string, to: string) =>
  call<WorkerStats>(api, 'GET', '/v1/team/worker/stats', { query: { from, to } });

/** The caller's one thread with the office (made on first use). */
export const teamChat = (api: Api) => call<ChatThread>(api, 'GET', '/v1/team/chat');
/** Newest page, oldest first; `before` pages back. */
export const teamChatMessages = (api: Api, before?: string) =>
  call<ChatMessage[]>(api, 'GET', '/v1/team/chat/messages', { query: { before } });
export const sendTeamChat = (api: Api, text: string) =>
  call<ChatMessage>(api, 'POST', '/v1/team/chat/messages', { body: { kind: 'text', text } });
export const readTeamChat = (api: Api) => call(api, 'POST', '/v1/team/chat/read', { body: {} });

export interface TeamNotice {
  id: number;
  audience: 'all' | 'leaders' | 'workers';
  title: string;
  body: string;
  pinned: boolean;
  created_at: string;
}
/** Active notices for the caller: pinned first, newest first. */
export const teamNotices = (api: Api) => call<TeamNotice[]>(api, 'GET', '/v1/team/notices');
