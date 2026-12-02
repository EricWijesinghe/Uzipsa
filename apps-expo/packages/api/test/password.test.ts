import { describe, expect, it } from '@jest/globals';

import { PASSWORD_ALPHABET, suggestPassword } from '../src/password';

const SHAPE = new RegExp(`^([${PASSWORD_ALPHABET}]{4}-){3}[${PASSWORD_ALPHABET}]{4}$`);

describe('suggestPassword', () => {
  it('matches the server: 56 symbols without look-alikes, 16 in groups of four', () => {
    expect(PASSWORD_ALPHABET).toHaveLength(56);
    expect(new Set(PASSWORD_ALPHABET).size).toBe(56);
    for (const c of '0O1lI') expect(PASSWORD_ALPHABET).not.toContain(c);
    const seen = new Set<string>();
    for (let i = 0; i < 200; i += 1) {
      const p = suggestPassword();
      expect(p).toMatch(SHAPE);
      seen.add(p!);
    }
    expect(seen.size).toBe(200);
  });

  it('drops bytes from 224 up, so no symbol is more likely than another', () => {
    // 224..255 would wrap onto the first 32 symbols; they are skipped, 0..15 then pick the first 16 in order.
    const bytes = [224, 255, 240, ...Array.from({ length: 16 }, (_, i) => i), 230];
    const p = suggestPassword((n) => Uint8Array.from({ length: n }, (_, i) => bytes[i % bytes.length]!));
    expect(p).toBe('ABCD-EFGH-JKLM-NPQR');
  });

  it('gives nothing without a secure random source', () => {
    expect(suggestPassword(null)).toBeNull();
  });
});
