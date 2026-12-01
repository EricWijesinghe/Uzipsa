import type { ChatMessage } from '@uzipsa/api';

import { kstDate } from './jobs';

export type StatsSpan = 'week' | 'month';

/** Visit dates of a stats span, both inclusive: the last seven days, or this month so far (KST). */
export function statsRange(span: StatsSpan, now = Date.now()): [string, string] {
  const today = kstDate(now);
  return span === 'week' ? [kstDate(now, -6), today] : [`${today.slice(0, 8)}01`, today];
}

/** The crew member's own lines sit on the right; the office's (staff, system) on the left. */
export const isMine = (m: Pick<ChatMessage, 'sender'>) => m.sender === 'crew';

/** A 0..1 rate as a whole percent. */
export const percent = (rate: number) => Math.round(rate * 100);
