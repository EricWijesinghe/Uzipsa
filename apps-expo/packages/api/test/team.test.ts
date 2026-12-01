import { describe, expect, it } from '@jest/globals';

import {
  approveTeamDevice,
  isApiError,
  memoryKeyStore,
  myCapabilities,
  TEAM_DEVICE_KEY,
  TEAM_DEVICE_SECRET,
  TEAM_KEY_HEADER,
  teamClaim,
  teamDeviceId,
  teamDevices,
  teamEntryCode,
  teamJob,
  teamJobs,
  teamVerify,
  teamWorkerMe,
} from '../src';
import { fakeApi } from '../src/testing';

const tokens = { access_token: 'a1', refresh_token: 'r1', role: 'pro', subject: 'p1', status: 'signed_in' };
const input = { phone: '01012345678', code: '123456', deviceId: 'tdevice-000000001', deviceLabel: 'android 34' };

describe('team sign-in', () => {
  it('stores the session and the device key the server binds this phone with', async () => {
    const { api, calls } = fakeApi(() => ({ body: { ...tokens, device_key: 'dk1' } }), 'team');
    const store = memoryKeyStore();
    expect(await teamVerify(api, input, store)).toEqual({ status: 'signed_in' });
    expect(store.data.get(TEAM_DEVICE_SECRET)).toBe('dk1');
    expect(calls[0]?.path).toBe('/v1/team/auth/verify');
    expect(calls[0]?.body).toEqual({
      phone: input.phone,
      code: input.code,
      device_id: input.deviceId,
      device_label: input.deviceLabel,
    });
    expect(api.session.snapshot()).toEqual({ signedIn: true, role: 'pro', subject: 'p1' });
  });

  it('proves the bound phone with its stored device key', async () => {
    const { api, calls } = fakeApi(() => ({ body: tokens }), 'team');
    const store = memoryKeyStore();
    await store.set(TEAM_DEVICE_SECRET, 'dk1');
    await teamVerify(api, input, store);
    expect(calls[0]?.body).toMatchObject({ device_id: input.deviceId, device_key: 'dk1' });
    expect(store.data.get(TEAM_DEVICE_SECRET)).toBe('dk1');
  });

  it('hands back the claim token while another phone holds the sign-in, and claims once approved', async () => {
    let approved = false;
    const { api, calls } = fakeApi((c) => {
      if (c.path === '/v1/team/auth/verify')
        return { status: 202, body: { status: 'pending', claim_token: 'ct', request_id: 'req1' } };
      return approved ? { body: tokens } : { status: 202, body: { status: 'pending' } };
    }, 'team');
    const store = memoryKeyStore();
    expect(await teamVerify(api, input, store)).toEqual({ status: 'pending', claimToken: 'ct', requestId: 'req1' });
    expect(api.session.snapshot().signedIn).toBe(false);
    expect(await teamClaim(api, 'ct', store)).toBe(false);
    approved = true;
    expect(await teamClaim(api, 'ct', store)).toBe(true);
    expect(calls.at(-1)?.body).toEqual({ claim_token: 'ct' });
    expect(api.session.snapshot().signedIn).toBe(true);
  });

  it('turns a refusal into an ApiError with the server code', async () => {
    const { api } = fakeApi(() => ({ status: 409, body: { error: { code: 'not_team_member' } } }), 'team');
    const e = await teamVerify(api, input, memoryKeyStore()).catch((x: unknown) => x);
    expect(isApiError(e, 'not_team_member')).toBe(true);
  });

  it('refuses a pending answer without a claim token', async () => {
    const { api } = fakeApi(() => ({ status: 202, body: { status: 'pending' } }), 'team');
    const e = await teamVerify(api, input, memoryKeyStore()).catch((x: unknown) => x);
    expect(isApiError(e, 'bad_response')).toBe(true);
  });

  it('makes the install id once and keeps it', async () => {
    const store = memoryKeyStore();
    const first = await teamDeviceId(store);
    expect(first).toMatch(/^t[0-9a-f]{32}$/);
    expect(await teamDeviceId(store)).toBe(first);
    expect(store.data.get(TEAM_DEVICE_KEY)).toBe(first);
  });
});

describe('team device hand-over', () => {
  it('turns a refusal of the hand-over into an ApiError', async () => {
    const { api } = fakeApi(() => ({ status: 403, body: { error: { code: 'forbidden' } } }), 'team');
    const e = await approveTeamDevice(api, 'd1', memoryKeyStore()).catch((x: unknown) => x);
    expect(isApiError(e, 'forbidden')).toBe(true);
  });
});

describe('team reads', () => {
  it('calls the team routes', async () => {
    const { api, calls } = fakeApi(() => ({ body: [] }), 'team');
    await teamJobs(api, '2030-01-01', '2030-01-07');
    await teamJob(api, 'j/1');
    await teamEntryCode(api, 'j1');
    await teamWorkerMe(api);
    await myCapabilities(api);
    await teamDevices(api);
    const store = memoryKeyStore();
    await store.set(TEAM_DEVICE_SECRET, 'dk1');
    await approveTeamDevice(api, 'd1', store);
    expect(calls.at(-1)?.headers.get(TEAM_KEY_HEADER)).toBe('dk1');
    expect(calls.map((c) => `${c.method} ${c.path}${c.query}`)).toEqual([
      'GET /v1/team/jobs?from=2030-01-01&to=2030-01-07',
      'GET /v1/team/jobs/j%2F1',
      'GET /v1/team/jobs/j1/entry-code',
      'GET /v1/team/worker/me',
      'GET /v1/me/capabilities',
      'GET /v1/team/devices',
      'POST /v1/team/devices/d1/approve',
    ]);
  });
});
