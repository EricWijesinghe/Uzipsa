import { describe, expect, it } from '@jest/globals';

import { secureKeyStore } from '../src/storage.web';

describe('web key store', () => {
  it('reads, writes and removes browser storage, and reports changes from other tabs', async () => {
    const data = new Map<string, string>();
    const handlers: ((e: { key: string | null }) => void)[] = [];
    const g = globalThis as Record<string, unknown>;
    const saved = { localStorage: g.localStorage, addEventListener: g.addEventListener };
    g.localStorage = {
      getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => void data.set(k, v),
      removeItem: (k: string) => void data.delete(k),
    };
    g.addEventListener = (type: string, h: (e: { key: string | null }) => void) => {
      if (type === 'storage') handlers.push(h);
    };
    try {
      await secureKeyStore.set('console.refresh', 'r1');
      await expect(secureKeyStore.get('console.refresh')).resolves.toBe('r1');
      await secureKeyStore.remove('console.refresh');
      await expect(secureKeyStore.get('console.refresh')).resolves.toBeNull();
      const seen: (string | null)[] = [];
      secureKeyStore.watch?.((k) => seen.push(k));
      handlers.forEach((h) => h({ key: 'console.refresh' }));
      expect(seen).toEqual(['console.refresh']);
    } finally {
      Object.assign(g, saved);
    }
  });
});
