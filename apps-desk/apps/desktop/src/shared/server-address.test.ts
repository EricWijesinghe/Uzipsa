import { describe, expect, it } from 'vitest';

import { connectSources, contentSecurityPolicy, serverAddress } from './server-address';

describe('서버 주소', () => {
  it('넣어 준 주소를 쓰고, 없거나 비어 있으면 개발용 주소를 쓴다', () => {
    expect(serverAddress('https://api.example.test')).toBe('https://api.example.test');
    expect(serverAddress(' https://api.example.test ')).toBe('https://api.example.test');
    expect(serverAddress(undefined)).toBe('http://localhost:8080');
    expect(serverAddress('')).toBe('http://localhost:8080');
    expect(serverAddress(8080)).toBe('http://localhost:8080');
  });

  it('화면이 닿아도 되는 곳은 서버의 REST 주소와 같은 서버의 WebSocket 주소다', () => {
    expect(connectSources('http://localhost:8080')).toStrictEqual([
      'http://localhost:8080',
      'ws://localhost:8080',
    ]);
    expect(connectSources('https://api.example.test/base/')).toStrictEqual([
      'https://api.example.test',
      'wss://api.example.test',
    ]);
  });

  it('보안 정책은 우리 묶음과 서버만 허락한다', () => {
    const policy = contentSecurityPolicy('https://api.example.test');

    expect(policy).toContain("default-src 'none'");
    expect(policy).toContain("script-src 'self'");
    expect(policy).toContain('connect-src https://api.example.test wss://api.example.test');
    expect(policy).not.toContain("'unsafe-eval'");
    expect(policy).not.toMatch(/script-src[^;]*unsafe-inline/);
  });
});
