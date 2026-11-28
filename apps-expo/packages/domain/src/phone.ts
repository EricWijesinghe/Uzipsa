/**
 * Shows a Korean phone number in its usual grouping: 010-1234-5678 (mobile), 02-1234-5678 (Seoul) or
 * 031-123-4567 (other landlines). A +82 prefix becomes the domestic form. Partial input formats as far as it can.
 */
export function formatKoreanPhone(raw: string): string {
  let d = phoneDigits(raw);
  if (d.startsWith('82') && (d.length === 11 || d.length === 12)) d = `0${d.slice(2)}`;
  const full = group(d, d.startsWith('02') ? 2 : 3);
  if (full) return full;
  if (d.length < 4) return d;
  if (d.length < 8) return `${d.slice(0, 3)}-${d.slice(3)}`;
  const mid = d.length === 11 ? 7 : 6;
  return `${d.slice(0, 3)}-${d.slice(3, mid)}-${d.slice(mid)}`;
}

function group(digits: string, areaLen: number): string | null {
  const n = digits.length;
  if (n < 9 || n > 11) return null;
  const midLen = n <= 10 ? Math.floor((n - areaLen) / 2) : n - areaLen - 4;
  const mid = areaLen + midLen;
  return `${digits.slice(0, areaLen)}-${digits.slice(areaLen, mid)}-${digits.slice(mid)}`;
}

/** Digits only, as the API takes them. */
export function phoneDigits(raw: string): string {
  return raw.replace(/\D/g, '');
}

/** A Korean mobile number: 010 (or an older 01x prefix) and 7–8 more digits. */
export const isMobile = (raw: string) => /^01[016789]\d{7,8}$/.test(phoneDigits(raw));
