// Developer calls (plan §5: `packages/api/dev.ts`): server jobs (update, channel, schedule, skip, backup, restart,
// rollback, key copy, heartbeat, domains, work host), domain aliases and their checklist, app links, the store-build
// baseline and the Toss payout switch. Imported only from the developer sections (apps/console/src/sections/dev),
// never re-exported from the package index. Until the variant stub lands, every console bundle carries them; the
// server's developer guard is what refuses a non-developer.
// shortcut: dev sections in all bundles, stub them per APP_VARIANT in M5.1 (plan §5, §7.8 bundle check).
// Every write is the developer's (owner + single-use step-up); admins only read the job states.

import type { Api } from './client';
import { isApiError } from './errors';
import { call } from './http';
import type { Json } from './v1';

const id = encodeURIComponent;

export type HostJobKind =
  | 'status-refresh'
  | 'backup-now'
  | 'update'
  | 'update-skip'
  | 'channel'
  | 'restart'
  | 'schedule'
  | 'domain-check'
  | 'domain-set'
  | 'workhost-set'
  | 'devhost-set'
  | 'edge-split'
  | 'heartbeat'
  | 'rollback'
  | 'keys-backup'
  | 'keys-confirm';

/** One server job as the API reads it back from the agent's status file. `step` is the agent's last line, untrusted text. */
export interface HostJob {
  id: string;
  kind: string;
  arg: string;
  state: string;
  step: string | null;
  created_at: string;
}

/** States after which a job never changes again; `unknown` means the agent never picked it up. */
export const FINAL_JOB_STATES = new Set(['ok', 'failed', 'rolled_back', 'rejected', 'cancelled', 'unknown']);
/** States in which a job may still finish. */
export const GOING_JOB_STATES = new Set(['queued', 'awaiting_approval', 'running']);

/** The newest 50 jobs, newest first. Admins may read them too. */
export const hostJobs = (api: Api) => call<{ jobs: HostJob[] }>(api, 'GET', '/v1/admin/host/jobs');
export const hostJob = (api: Api, jobId: string) => call<HostJob>(api, 'GET', `/v1/admin/host/jobs/${id(jobId)}`);

/** Queues one job (202). Developer + step-up for every kind but `status-refresh`; one Idempotency-Key per press. */
export const queueHostJob = (api: Api, kind: HostJobKind, arg = '') =>
  call<HostJob>(api, 'POST', '/v1/admin/host/jobs', { body: { kind, arg }, idempotent: true });

/** The job's published result (untrusted text), or null once pruned or when there is none. */
export async function hostJobOutput(api: Api, jobId: string): Promise<string | null> {
  try {
    return (await call<{ text?: string }>(api, 'GET', `/v1/admin/host/jobs/${id(jobId)}/output`)).text ?? null;
  } catch (e) {
    if (isApiError(e) && e.status === 404) return null;
    throw e;
  }
}

/** The owner saved the sealed key copy off the server: recorded once, then the agent deletes its copy. */
export const keepKeyCopy = (api: Api, jobId: string) => call(api, 'POST', `/v1/admin/host/jobs/${id(jobId)}/kept`);

export interface WaitOptions {
  /** States that end the wait early (e.g. `running` for a domain move, which restarts the API). */
  until?: readonly string[];
  limitMs?: number;
  /** A job still `queued` after this long was never picked up: the last answer is returned. */
  claimMs?: number;
  pollMs?: number;
  /** False once the screen is gone: the wait stops at the next round. */
  alive?: () => boolean;
}

/**
 * Polls one job until its state is final (or in `until`) and returns the last answer. A restart or domain move
 * recreates the API, so an offline or 5xx answer means "ask again".
 */
export async function waitHostJob(api: Api, jobId: string, opts: WaitOptions = {}): Promise<HostJob> {
  const { until = [], limitMs = 600_000, claimMs = 180_000, pollMs = 2_000, alive = () => true } = opts;
  const started = Date.now();
  let job = await hostJob(api, jobId);
  while (alive() && !FINAL_JOB_STATES.has(job.state) && !until.includes(job.state)) {
    const waited = Date.now() - started;
    if (waited >= limitMs || (job.state === 'queued' && waited >= claimMs)) break;
    await new Promise((r) => setTimeout(r, pollMs));
    try {
      job = await hostJob(api, jobId);
    } catch (e) {
      if (!(isApiError(e) && (e.status === 0 || e.status >= 500))) throw e;
    }
  }
  return job;
}

/** `{current, aliases: [{host}], checklist: [{id, done, value?}], edge: {work_host?, split?}}`. */
export const domains = (api: Api) => call<Json>(api, 'GET', '/v1/admin/domains');
/** Developer + step-up. */
export const tickDomainChecklist = (api: Api, itemId: string, done: boolean) =>
  call(api, 'PUT', `/v1/admin/domains/checklist/${id(itemId)}`, { body: { done } });
/** Developer + step-up: the former address stops answering. */
export const retireDomain = (api: Api, host: string) => call(api, 'DELETE', `/v1/admin/domains/${id(host)}`);

export interface AppLinksInput {
  android_cert_sha256: string[];
  apple_team_id: string | null;
  android_packages: string[];
  ios_bundle_ids: string[];
}
export const appLinks = (api: Api) => call<Json>(api, 'GET', '/v1/admin/app-links');
/** Developer + step-up. */
export const putAppLinks = (api: Api, body: AppLinksInput) => call<Json>(api, 'PUT', '/v1/admin/app-links', { body });
/** What the two well-known files would hold with these values (`assetlinks`, `aasa`, null when empty). */
export const verifyAppLinks = (api: Api, body: AppLinksInput) =>
  call<Json>(api, 'POST', '/v1/admin/app-links/verify', { body });

/** Developer + step-up: today's business values become the new store-build baseline. */
export const ackStoreBuild = (api: Api, buildUrl: string) =>
  call<Json>(api, 'POST', '/v1/admin/setup/store-build/ack', { body: buildUrl ? { build_url: buildUrl } : {} });

/** Developer + step-up. */
export const setPayoutSwitch = (api: Api, on: boolean) =>
  call<Json>(api, 'PUT', '/v1/admin/setup/payout/switch', { body: { on } });

/** One line of `AppLinksInput` text per value, blank lines dropped. */
export const lines = (text: string) =>
  text
    .split('\n')
    .map((l) => l.trim())
    .filter(Boolean);

/** A domain name the agent accepts (lowercase labels, an ASCII or punycode top level). */
export const DOMAIN_RE = /^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+([a-z]{2,63}|xn--[a-z0-9-]{1,59})$/;

/** `off`, or a weekday or `daily` and a 24-hour time (`mon@04:00`, `daily@04:00`), as `HostJobs.validSchedule` checks. */
export function scheduleArg(day: string, time: string): string | null {
  if (day === 'off') return 'off';
  const hhmm = time.trim();
  return /^(daily|mon|tue|wed|thu|fri|sat|sun)$/.test(day) && /^([01]\d|2[0-3]):[0-5]\d$/.test(hhmm)
    ? `${day}@${hhmm}`
    : null;
}

/** The agent's heartbeat URL rule: https, a host, no `=` (job files are key=value lines), quotes or spaces. */
export function heartbeatArg(url: string): string | null {
  const u = url.trim();
  if (u === 'off') return 'off';
  return /^https:\/\/[A-Za-z0-9.-]+(:\d{1,5})?(\/[A-Za-z0-9._~%/:@+?-]*)?$/.test(u) ? u : null;
}

/** The key-copy passphrase as the agent wants it: lowercase hex of its UTF-8 bytes. */
export const passphraseHex = (pass: string) =>
  Array.from(new TextEncoder().encode(pass), (b) => b.toString(16).padStart(2, '0')).join('');

/** Base64 text from the agent -> bytes for the download. */
export function base64Bytes(text: string): Uint8Array {
  const bin = atob(text.trim());
  return Uint8Array.from(bin, (c) => c.charCodeAt(0));
}

// M7.5 cutover per old system (CutoverRoutes): the checklist, the flip and the staged old-domain 301 list.
export type CutoverSource = 'counselor' | 'cleanus' | 'brain';
export interface CutoverRun {
  id: string;
  committed_at: string | null;
  report_hash: string | null;
  summary_ko: string | null;
}
export interface CutoverRow {
  source: CutoverSource;
  /** feature.cutover.<source> is on. */
  on: boolean;
  announced_at: string | null;
  frozen_at: string | null;
  flipped_at: string | null;
  last_import: CutoverRun | null;
  signed: { batch_id: string; at: string | null; by: string | null } | null;
  /** Error codes of the steps still open, in checklist order; empty: the flip may go. */
  missing: string[];
}
export interface CutoverRedirect {
  host: string;
  source: CutoverSource;
  target: string;
}
export interface CutoverServed extends CutoverRedirect {
  /** 12 months after the system's flip; null until it is flipped. */
  until: string | null;
  location: string;
  state: 'off' | 'waiting' | 'live' | 'expired';
}
export interface CutoverDoc {
  sources: CutoverRow[];
  redirects: CutoverServed[];
  switch_on: boolean;
  keep_months: number;
}
export const cutover = (api: Api) => call<CutoverDoc>(api, 'GET', '/v1/admin/cutover');
export const tickCutoverStep = (api: Api, source: CutoverSource, step: 'announce' | 'freeze', done: boolean) =>
  call<CutoverDoc>(api, 'PUT', `/v1/admin/cutover/${id(source)}/steps/${step}`, { body: { done } });
export const flipCutover = (api: Api, source: CutoverSource) =>
  call<CutoverDoc>(api, 'POST', `/v1/admin/cutover/${id(source)}/flip`);
export const putCutoverRedirects = (api: Api, redirects: CutoverRedirect[]) =>
  call<CutoverDoc>(api, 'PUT', '/v1/admin/cutover/redirects', { body: { redirects } });

const SOURCES: readonly string[] = ['counselor', 'cleanus', 'brain'];

/**
 * The redirect list as typed, one per line: `old-host source /path` (blank lines skipped). Returns the rows, or the
 * 1-based number of the first line that does not read; the server checks hosts and paths again.
 */
export function redirectRows(text: string): CutoverRedirect[] | number {
  const rows: CutoverRedirect[] = [];
  const all = text.split('\n');
  for (let i = 0; i < all.length; i++) {
    const parts = (all[i] ?? '').trim().split(/\s+/).filter(Boolean);
    if (parts.length === 0) continue;
    const [host, source, target] = parts;
    if (
      parts.length !== 3 ||
      !host ||
      !source ||
      !target ||
      !DOMAIN_RE.test(host.toLowerCase()) ||
      !SOURCES.includes(source) ||
      !target.startsWith('/')
    )
      return i + 1;
    rows.push({ host: host.toLowerCase(), source: source as CutoverSource, target });
  }
  return rows;
}

export const redirectText = (rows: readonly CutoverRedirect[]) =>
  rows.map((r) => `${r.host} ${r.source} ${r.target}`).join('\n');
