import { afterEach, describe, expect, it } from '@jest/globals';

import { apiBase, createConsoleApi, createQueryClient } from '../src/api';

describe('console api', () => {
  const env = process.env.EXPO_PUBLIC_API_BASE;
  afterEach(() => {
    process.env.EXPO_PUBLIC_API_BASE = env;
  });

  it('uses the build-time origin, else the page origin', () => {
    process.env.EXPO_PUBLIC_API_BASE = 'http://localhost:8080//';
    expect(apiBase()).toBe('http://localhost:8080');
    expect(createConsoleApi().session.namespace).toBe('console');
    expect(createQueryClient().getDefaultOptions().mutations?.retry).toBe(0);
    delete process.env.EXPO_PUBLIC_API_BASE;
    const g = globalThis as { window?: unknown };
    const saved = g.window;
    g.window = { location: { origin: 'https://uzipsa.co.kr' } };
    try {
      expect(apiBase()).toBe('https://uzipsa.co.kr');
      delete g.window;
      expect(() => apiBase()).toThrow('EXPO_PUBLIC_API_BASE is not set');
    } finally {
      g.window = saved;
    }
  });
});
