import { afterEach, describe, expect, it, jest } from '@jest/globals';

import { passkeyAssertion } from '@uzipsa/api';

import { refreshCookieFor } from '../src/api';
import { codeDigits, groupKey, qrRuns } from '../src/mfa';
import { stepUpMode, stepUpPasskeyHere } from '../src/stepup';

describe('sign-in factors in the console', () => {
  it('draws a square QR code with dark runs inside it', () => {
    const { n, runs } = qrRuns(
      'otpauth://totp/work.example.com:a%40b.kr?secret=JBSWY3DPEHPK3PXP&issuer=work.example.com',
    );
    expect(n).toBeGreaterThanOrEqual(21);
    expect((n - 17) % 4).toBe(0);
    expect(runs.length).toBeGreaterThan(0);
    for (const [y, x, w] of runs) {
      expect(y).toBeLessThan(n);
      expect(x + w).toBeLessThanOrEqual(n);
    }
    // The top-left finder pattern starts with a run of 7 dark modules.
    expect(runs[0]).toEqual([0, 0, 7]);
  });

  it('formats the setup key and the typed code', () => {
    expect(groupKey('JBSWY3DPEHPK3PXP')).toBe('JBSW Y3DP EHPK 3PXP');
    expect(codeDigits(' 123 456 7')).toBe('123456');
  });

  it('asks for the factor once the account has one, else the password', () => {
    expect(stepUpMode(null)).toBe('password');
    expect(stepUpMode({ totp: false, passkeys: [] })).toBe('password');
    expect(stepUpMode({ totp: true, passkeys: [] })).toBe('factor');
    expect(
      stepUpMode({ totp: false, passkeys: [{ id: 'p', name: 'n', host: 'h', created_at: '', last_used_at: null }] }),
    ).toBe('factor');
  });

  it('offers a passkey step-up only when one was made on this host', () => {
    expect(stepUpPasskeyHere(null)).toBe(false);
    expect(stepUpPasskeyHere({ methods: ['totp', 'recovery'] })).toBe(false);
    expect(stepUpPasskeyHere({ methods: ['passkey', 'recovery'] })).toBe(true);
  });

  it('uses the refresh cookie only on the API origin over https or localhost', () => {
    const https = { origin: 'https://work.example.com', protocol: 'https:', hostname: 'work.example.com' };
    expect(refreshCookieFor('https://work.example.com', https)).toBe(true);
    expect(refreshCookieFor('https://api.example.com', https)).toBe(false);
    expect(
      refreshCookieFor('http://localhost:8080', {
        origin: 'http://localhost:8080',
        protocol: 'http:',
        hostname: 'localhost',
      }),
    ).toBe(true);
    expect(
      refreshCookieFor('http://192.168.0.5', {
        origin: 'http://192.168.0.5',
        protocol: 'http:',
        hostname: '192.168.0.5',
      }),
    ).toBe(false);
    expect(refreshCookieFor('https://work.example.com', null)).toBe(false);
  });
});

describe('passkey prompt errors', () => {
  const g = globalThis as { PublicKeyCredential?: unknown; navigator?: unknown };
  const saved = { pkc: g.PublicKeyCredential, nav: g.navigator };
  afterEach(() => {
    g.PublicKeyCredential = saved.pkc;
    Object.defineProperty(globalThis, 'navigator', { value: saved.nav, configurable: true, writable: true });
  });
  const failWith = (name: string) => {
    g.PublicKeyCredential = function PublicKeyCredential() {};
    const credentials = { get: () => Promise.reject(Object.assign(new Error(name), { name })), create: jest.fn() };
    Object.defineProperty(globalThis, 'navigator', { value: { credentials }, configurable: true, writable: true });
    return passkeyAssertion({ challenge_id: 'c1', public_key: { challenge: 'AA', allowCredentials: [] } });
  };

  it('reads a closed or timed-out prompt as a cancel and anything else as a failure to show', async () => {
    await expect(failWith('NotAllowedError')).rejects.toMatchObject({ code: 'cancelled' });
    await expect(failWith('AbortError')).rejects.toMatchObject({ code: 'cancelled' });
    await expect(failWith('SecurityError')).rejects.toMatchObject({ code: 'passkey_failed' });
  });
});
