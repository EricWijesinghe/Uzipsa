// Worker pool helpers for the 근무 tab (M3.3): which days a worker can answer or mark off, and pill copy and tone.

import type { CrewDayStatus } from '@uzipsa/api';
import type { MessageKey } from '@uzipsa/i18n';

import { kstDate } from './jobs';

/** The worker sees two weeks ahead; the leader one. */
export const WORKER_DAYS_AHEAD = 13;
export const LEADER_DAYS_AHEAD = 6;
/** The most workers one ask picks in the app (the server allows 20; bigger asks go through the office). */
export const MAX_ASK = 5;

export const DAY_KEYS: Record<CrewDayStatus, MessageKey> = {
  pending: 'crDayPending',
  accepted: 'crDayAccepted',
  auto_accepted: 'crDayAuto',
  rejected: 'crDayRejected',
};

export const dayTone = (status: CrewDayStatus) =>
  status === 'pending' ? ('requested' as const) : status === 'rejected' ? ('cancelled' as const) : ('paid' as const);

/** Only a pending offer for today or later can be answered (the server says the same). */
export const canAnswer = (day: { status: CrewDayStatus; date: string }, today: string) =>
  day.status === 'pending' && day.date >= today;

/** [today, today + `ahead`] in KST. */
export const ahead = (days: number, now = Date.now()): [string, string] => [kstDate(now), kstDate(now, days)];

/** `count` KST dates starting `from` days after today. */
export const dates = (from: number, count: number, now = Date.now()) =>
  Array.from({ length: count }, (_, i) => kstDate(now, from + i));

/** Dates a worker may mark off (tomorrow on) and whether each is locked by a standing day with a leader. */
export function offDays(days: readonly { date: string; status: CrewDayStatus }[], now = Date.now()) {
  const taken = new Set(days.filter((d) => d.status !== 'rejected').map((d) => d.date));
  return dates(1, WORKER_DAYS_AHEAD, now).map((date) => ({ date, locked: taken.has(date) }));
}

/** "12.02": short date label. */
export const shortDate = (date: string) => date.slice(5).replace('-', '.');
