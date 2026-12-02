import { describe, expect, it } from 'vitest';

import { createTransport } from '../http/transport';

import { ACCESS_TTL_FALLBACK_MS, accessExpiresAt, createSession } from './session';
import { createMemoryTokenStore } from './token-store';

describe('접근 토큰의 만료', () => {
  it('우집사 JWT 의 exp 로 갱신 때를 정하고, 읽지 못하면 서버의 수명(15분)으로 본다', () => {
    const payload = btoa(JSON.stringify({ sub: 'staff-1', exp: 2_000 }))
      .replace(/\+/gu, '-')
      .replace(/\//gu, '_')
      .replace(/=+$/u, '');
    expect(accessExpiresAt(`h.${payload}.s`, 0)).toBe(2_000_000);
    expect(accessExpiresAt('not-a-jwt', 5)).toBe(5 + ACCESS_TTL_FALLBACK_MS);
  });

  it('로그인한 직원의 id 를 기억하고, 세션이 끝나면 지운다', async () => {
    const session = createSession({
      transport: createTransport({ baseUrl: 'http://server.test' }),
      store: createMemoryTokenStore(),
    });
    await session.accept({
      accessToken: 'a',
      refreshToken: 'r',
      role: 'staff_consultant',
      subject: 'staff-9',
    });
    expect(session.subject()).toBe('staff-9');
    await session.end('logout');
    expect(session.subject()).toBeNull();
  });
});
