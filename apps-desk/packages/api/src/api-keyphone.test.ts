import { describe, expect, it } from 'vitest';

import { createApi } from './api';
import { createMemoryTokenStore } from './auth/token-store';
import { createFakeServer, failure, json } from './testing/fake-server';
import responses from './testing/server-responses.json';

import type { Api } from './api';
import type { FakeServer } from './testing/fake-server';

interface Fixture {
  readonly server: FakeServer;
  readonly api: Api;
}

async function signedIn(): Promise<Fixture> {
  const server = createFakeServer();
  server.on('POST', '/v1/auth/staff/login', () => json(200, responses.login));
  server.on('GET', '/v1/desk/me', () => json(200, responses.me));
  const api = createApi({
    baseUrl: server.baseUrl,
    refreshTokenStore: createMemoryTokenStore(),
    fetch: server.fetch,
  });
  await api.auth.login({ loginId: 'agent02', password: 'password1' });
  return { server, api };
}

describe('내 키폰에 붙기', () => {
  it('내 키폰의 로그인 정보를 받고, 키폰에 붙어 있음 · 떨어짐을 알린다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/phones/11/centrex-login', () => json(200, responses.phoneLogin));
    server.on('PUT', '/v1/desk/phones/11/program', () => json(200, responses.ok));
    server.on('DELETE', '/v1/desk/phones/11/program', () => json(200, responses.ok));

    const login = await api.phones.centrexLogin(11);
    await api.phones.programConnected(11);
    await api.phones.programDisconnected(11);

    expect(login).toStrictEqual(responses.phoneLogin.data);
    expect(server.requests.slice(-2).map((request) => request.method)).toStrictEqual([
      'PUT',
      'DELETE',
    ]);
  });

  it('남의 키폰의 로그인 정보는 받지 못한다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/phones/12/centrex-login', () => failure(403, 'PHONE_NOT_MINE'));

    await expect(api.phones.centrexLogin(12)).rejects.toMatchObject({ code: 'PHONE_NOT_MINE' });
  });
});

describe('녹음 기록', () => {
  it('녹음 파일을 저장했다고 알린다. 통화 상세에는 그 파일이 어느 자리의 PC 에 있는지 실려 온다', async () => {
    const { server, api } = await signedIn();
    server.on('POST', '/v1/desk/calls/101/recordings', () => json(200, responses.ok));
    server.on('GET', '/v1/desk/calls/101', () => json(200, responses.callDetail));

    await api.calls.reportRecording(101, {
      phoneId: 11,
      fileName: '0002-01012345678_20261110140508_mix.wav',
    });
    const detail = await api.calls.get(101);

    expect(server.requests.at(-2)?.body).toStrictEqual({
      phoneId: 11,
      fileName: '0002-01012345678_20261110140508_mix.wav',
    });
    expect(detail.recordings).toHaveLength(1);
    expect(detail.recordings[0]).toMatchObject({
      phone: { id: 11, label: '자리 2' },
      fileName: '0002-01012345678_20261110140508_mix.wav',
    });
  });
});
