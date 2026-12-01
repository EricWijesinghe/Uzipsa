// Field flow logic for the leader's screens (M3.4), kept apart from the views so it is tested without rendering.

import type { Collect, FieldState, SettleItem, SettleRow } from '@uzipsa/api';

/** Query keys of the field screens, under the team app's ['team'] root. */
export const fieldKey = (bookingId: string) => ['team', 'field', bookingId] as const;
export const settleKey = (date: string) => ['team', 'settle', date] as const;

/** The server's caps (TeamField.MAX_EXTRA, TeamSettleRoutes.MAX_EXPENSE, the note length). */
export const MAX_EXTRA = 5_000_000;
export const MAX_EXPENSE = 1_000_000;
export const MAX_NOTE = 200;

/** Digits only (commas and spaces allowed while typing), else null. */
export function amountOf(text: string): number | null {
  const digits = text.replace(/[,\s]/g, '');
  if (!/^\d{1,9}$/.test(digits)) return null;
  return Number(digits);
}

/** "12.01 14:05" in Korea time for an ISO instant. */
export function kstStamp(iso: string): string {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return iso;
  const d = new Date(ms + 9 * 3_600_000).toISOString();
  return `${d.slice(5, 7)}.${d.slice(8, 10)} ${d.slice(11, 16)}`;
}

/** A 추가금 to save: in range, with a reason whenever it is not 0. */
export function extraInput(amount: string, note: string): { amount: number; note: string } | null {
  const n = amountOf(amount);
  const why = note.trim();
  if (n === null || n > MAX_EXTRA || why.length > MAX_NOTE) return null;
  if (n > 0 && !why) return null;
  return { amount: n, note: why };
}

/** A text from the leader's own phone, body filled in (iOS joins the body with `&`, Android with `?`). */
export function smsUrl(phone: string, body: string, os: string): string {
  const to = phone.replace(/[^\d+]/g, '');
  return `sms:${to}${os === 'ios' ? '&' : '?'}body=${encodeURIComponent(body)}`;
}

/** Which field steps the job allows now. */
export function fieldSteps(f: Pick<FieldState, 'balance_requested_at' | 'settlement'>) {
  const locked = !!f.settlement?.approved_at;
  return {
    locked,
    extra: !locked && !f.balance_requested_at,
    balance: !locked,
  };
}

export type DraftRow = { collect: Collect; expense: string; note: string };

/** The settle form as the server last saw it; unsettled jobs start as the office's when nothing is owed. */
export function settleDraft(rows: readonly SettleRow[]): Record<string, DraftRow> {
  const out: Record<string, DraftRow> = {};
  for (const r of rows) {
    const collect: Collect = r.settled_at
      ? r.settle_kind === 'leader_collected'
        ? 'leader'
        : 'office'
      : r.owed > 0 && r.balance_collect !== 'office'
        ? 'leader'
        : 'office';
    out[r.booking_id] = {
      collect,
      expense: r.expense_amount > 0 ? String(r.expense_amount) : '',
      note: r.expense_note ?? '',
    };
  }
  return out;
}

export type SettleProblem = { bookingId: string; problem: 'expense' | 'note' | 'nothing_owed' };

/** The settle request for every open job, or the first row the leader must fix. */
export function settleItems(
  rows: readonly SettleRow[],
  draft: Record<string, DraftRow>,
): { items: SettleItem[] } | SettleProblem {
  const items: SettleItem[] = [];
  for (const r of rows) {
    if (r.approved_at || r.in_payout || r.state === 'paid' || r.state === 'held') continue;
    const d = draft[r.booking_id];
    if (!d) continue;
    const expense = d.expense.trim() ? amountOf(d.expense) : 0;
    if (expense === null || expense > MAX_EXPENSE) return { bookingId: r.booking_id, problem: 'expense' };
    const note = d.note.trim();
    if ((expense > 0 && !note) || note.length > MAX_NOTE) return { bookingId: r.booking_id, problem: 'note' };
    if (d.collect === 'leader' && r.owed <= 0) {
      return { bookingId: r.booking_id, problem: 'nothing_owed' };
    }
    items.push({
      booking_id: r.booking_id,
      collect: d.collect,
      ...(expense > 0 ? { expense_amount: expense, expense_note: note } : {}),
    });
  }
  return { items };
}
