import type { MessageKey } from '@uzipsa/i18n';
import type { TeamJob } from '@uzipsa/api';

import { progressKey } from './progress';

export type Span = 'today' | 'tomorrow' | 'week';

const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;
const WEEK_DAYS = 6;

/** The KST calendar date `days` after today, as YYYY-MM-DD (visits are booked in Korean dates). */
export function kstDate(now: number, days = 0): string {
  return new Date(now + KST_OFFSET_MS + days * DAY_MS).toISOString().slice(0, 10);
}

/** The visit-date range of a span: [from, to], both inclusive. */
export function spanRange(span: Span, now = Date.now()): [string, string] {
  if (span === 'tomorrow') return [kstDate(now, 1), kstDate(now, 1)];
  return [kstDate(now), kstDate(now, span === 'week' ? WEEK_DAYS : 0)];
}

/** Status pill copy of a booking status (negative = cancelled). */
export function statusKey(status: number): MessageKey {
  if (status < 0) return 'tmStCancelled';
  if (status >= 3) return 'tmSt3';
  return (['tmSt0', 'tmSt1', 'tmSt2'] as const)[status] ?? 'tmSt2';
}

/** The job's pill, the same in the list and the detail: the field step while a confirmed job runs, else the status. */
export const jobPillKey = (job: Pick<TeamJob, 'status' | 'progress'>): MessageKey =>
  job.progress && job.status === 2 ? progressKey(job.progress) : statusKey(job.status);

/** Pill colour of a booking status. */
export function statusTone(status: number) {
  if (status < 0) return 'cancelled' as const;
  if (status >= 3) return 'done' as const;
  return status === 2 ? ('paid' as const) : ('requested' as const);
}

/** tel: and sms: links take digits only. */
export const dialUrl = (scheme: 'tel' | 'sms', phone: string) => `${scheme}:${phone.replace(/[^0-9+]/g, '')}`;

/** Road address and detail on one line, or null while the customer is hidden. */
export function addressLine(job: Pick<TeamJob, 'address'>): string | null {
  const a = job.address;
  if (!a) return null;
  return [a.road_address, a.detail].filter((p) => p && p.trim()).join(' ') || null;
}

/** The customer's written requests: every non-empty text value of visit_notes. */
export function notesLines(job: Pick<TeamJob, 'visit_notes'>): string[] {
  return Object.values(job.visit_notes ?? {}).filter((v): v is string => typeof v === 'string' && v.trim() !== '');
}
