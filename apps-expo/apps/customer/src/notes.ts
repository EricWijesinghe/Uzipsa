import type { Booking } from '@uzipsa/api';

/** Most characters of the visit request (c13b; the server checks the same limit). */
export const NOTES_MAX = 500;

const note = (b: Pick<Booking, 'visit_notes'>, key: string) => {
  const v = (b.visit_notes as Record<string, unknown> | undefined)?.[key];
  return typeof v === 'string' ? v.trim() : '';
};

/** The one visit request text: older bookings kept parking apart from the rest, so both are read. */
export const notesText = (b: Pick<Booking, 'visit_notes'>) =>
  [note(b, 'parking'), note(b, 'other')].filter(Boolean).join('\n');

/** First line of the request, shown under the 방문 요청사항 row. */
export const notesPreview = (b: Pick<Booking, 'visit_notes'>) => notesText(b).split('\n')[0] ?? '';

/** A chip's sentence put at the end of the text: "… 반려동물이 있어요." */
export const appendNote = (text: string, sentence: string) => [text.trim(), `${sentence}.`].filter(Boolean).join(' ');
