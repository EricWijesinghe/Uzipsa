import { useSyncExternalStore } from 'react';

import type { ConsultDraft } from '@uzipsa/domain';

/**
 * The consultation being put together: service detail or the quote questions, then address, then the wished day.
 * It lives above the router, so the sign-in sheet and the address form leave it as it was.
 */
export interface Draft {
  service: string;
  /** Quote services ask the server for their own slots (`?quote=true`). */
  quote: boolean;
  needsPrep: boolean;
  unitIndex: number | null;
  counts?: number[];
  answers?: Record<string, unknown>;
  /** Price shown to the customer (예상 금액); null when the consultation sets it. */
  estimate: number | null;
  addressId?: string;
  visitDate?: string;
  startHour?: number;
}

let draft: Draft | null = null;
const listeners = new Set<() => void>();

export const getDraft = () => draft;

export function setDraft(next: Draft | null) {
  draft = next;
  listeners.forEach((l) => l());
}

export function updateDraft(patch: Partial<Draft>) {
  if (draft) setDraft({ ...draft, ...patch });
}

const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => listeners.delete(l);
};

export const useDraft = () => useSyncExternalStore(subscribe, getDraft, getDraft);

/** The request body's input, once address, day and hour are chosen. */
export function consultDraft(d: Draft | null): ConsultDraft | null {
  if (!d?.addressId || !d.visitDate || d.startHour === undefined) return null;
  return {
    service_code: d.service,
    unit_index: d.unitIndex,
    ...(d.counts ? { counts: d.counts } : {}),
    address_id: d.addressId,
    visit_date: d.visitDate,
    start_hour: d.startHour,
    ...(d.answers ? { answers: d.answers } : {}),
  };
}
