import { afterEach, describe, expect, it, jest } from '@jest/globals';

import { addPasskey, passkeyAssertion, passkeysSupported, setNativePasskeys, type NativePasskeys } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';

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

describe('native passkeys (console apps)', () => {
  afterEach(() => setNativePasskeys(null));
  const options = {
    challenge_id: 'c1',
    public_key: { challenge: 'AA', rpId: 'work.example.com', allowCredentials: [] },
  };
  const assertion = { clientDataJSON: 'cd', authenticatorData: 'ad', signature: 'sig' };
  const platform = (over: Partial<NativePasskeys>): NativePasskeys => ({
    supported: () => true,
    get: async () => ({ id: 'id1', rawId: 'raw1', response: assertion }),
    create: async () => ({ id: 'id1', response: { clientDataJSON: 'cd' } }),
    ...over,
  });

  it('hands the server options to the platform as they are and maps the answer to a proof', async () => {
    const get = jest.fn(async (_request: Record<string, unknown>) => ({ id: 'id1', response: assertion }));
    setNativePasskeys(platform({ get }));
    expect(passkeysSupported()).toBe(true);
    await expect(passkeyAssertion(options)).resolves.toEqual({
      challenge_id: 'c1',
      credential_id: 'id1',
      client_data_json: 'cd',
      authenticator_data: 'ad',
      signature: 'sig',
    });
    expect(get).toHaveBeenCalledWith(options.public_key);
  });

  it('reads a closed prompt or a timeout as a cancel and no passkey as a failure to show', async () => {
    const failWith = (error: string) => {
      setNativePasskeys(platform({ get: () => Promise.reject({ error, message: error }) }));
      return passkeyAssertion(options);
    };
    await expect(failWith('UserCancelled')).rejects.toMatchObject({ code: 'cancelled' });
    await expect(failWith('TimedOut')).rejects.toMatchObject({ code: 'cancelled' });
    await expect(failWith('NoCredentials')).rejects.toMatchObject({ code: 'passkey_failed' });
  });

  it('follows the platform on support and falls back to the browser once removed', () => {
    setNativePasskeys(platform({ supported: () => false }));
    expect(passkeysSupported()).toBe(false);
    setNativePasskeys(null);
    expect(passkeysSupported()).toBe(false); // the test runtime has no WebAuthn either
  });

  const registration = () => {
    const { api, calls } = fakeApi((c: FakeCall) => {
      if (c.path === '/v1/admin/me/mfa/passkeys/options')
        return { body: { challenge_id: 'r1', public_key: { challenge: 'BB', rp: { id: 'work.example.com' } } } };
      if (c.path === '/v1/admin/me/mfa/passkeys') return { body: { id: 'p1', recovery_codes: ['x'] } };
      return undefined;
    }, 'console');
    return { api, calls };
  };

  it('adds a passkey where the platform hands over the public key (Android)', async () => {
    const { api, calls } = registration();
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'me' });
    setNativePasskeys(
      platform({
        create: async () => ({
          id: 'id9',
          rawId: 'raw9',
          response: { clientDataJSON: 'cd', authenticatorData: 'ad', publicKey: 'spki', publicKeyAlgorithm: -7 },
        }),
      }),
    );
    await expect(addPasskey(api, 'Phone')).resolves.toEqual(['x']);
    const saved = calls.find((c) => c.path === '/v1/admin/me/mfa/passkeys');
    expect(saved?.body).toEqual({
      challenge_id: 'r1',
      credential_id: 'raw9',
      client_data_json: 'cd',
      authenticator_data: 'ad',
      public_key: 'spki',
      public_key_algorithm: -7,
      transports: [],
      name: 'Phone',
    });
  });

  it('sends the user to the web console where the platform gives only an attestation (iOS)', async () => {
    const { api, calls } = registration();
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'me' });
    setNativePasskeys(platform({}));
    await expect(addPasskey(api, 'Phone')).rejects.toMatchObject({ code: 'passkey_add_on_web' });
    expect(calls.some((c) => c.path === '/v1/admin/me/mfa/passkeys')).toBe(false);
  });
});
