import { beforeEach, describe, expect, it, jest } from '@jest/globals';

// A fake SQLCipher: one file keyed by whatever key first opened it; deleting it while a handle is open throws, as
// expo-sqlite does.
const mockDisk: { key: string | null; exists: boolean; open: number; cipher: boolean } = {
  key: null,
  exists: false,
  open: 0,
  cipher: true,
};
const mockSecure = new Map<string, string>();

jest.mock('expo-crypto', () => ({ getRandomBytes: (n: number) => new Uint8Array(n).fill(0xab) }));
jest.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 1,
  getItemAsync: async (k: string) => mockSecure.get(k) ?? null,
  setItemAsync: async (k: string, v: string) => void mockSecure.set(k, v),
}));
jest.mock('expo-sqlite', () => ({
  openDatabaseAsync: async () => {
    mockDisk.open += 1;
    let key: string | null = null;
    let closed = false;
    return {
      getAllAsync: async (sql: string) => {
        if (sql === 'PRAGMA cipher_version') return mockDisk.cipher ? [{ cipher_version: '4.6.1' }] : [];
        if (mockDisk.exists && mockDisk.key !== key) throw new Error('file is not a database');
        mockDisk.exists = true;
        mockDisk.key = key;
        return [];
      },
      execAsync: async (sql: string) => void (key = /x'([0-9a-f]+)'/.exec(sql)?.[1] ?? null),
      runAsync: async () => undefined,
      withTransactionAsync: async (task: () => Promise<void>) => task(),
      closeAsync: async () => {
        if (!closed) mockDisk.open -= 1;
        closed = true;
      },
    };
  },
  deleteDatabaseAsync: async () => {
    if (mockDisk.open > 0) throw new Error('database is open');
    mockDisk.exists = false;
    mockDisk.key = null;
  },
}));

// eslint-disable-next-line @typescript-eslint/no-require-imports
const { openSecureDb } = require('../src/secure-db') as typeof import('../src/secure-db');

beforeEach(() => {
  Object.assign(mockDisk, { key: null, exists: false, open: 0, cipher: true });
  mockSecure.clear();
});

describe('openSecureDb', () => {
  it('keys a new store from a random key kept in the secure store, and reopens it with the same key', async () => {
    await openSecureDb();
    expect(mockSecure.get('uzipsa.offline.key')).toBe('ab'.repeat(32));
    expect(mockDisk.key).toBe('ab'.repeat(32));
    await openSecureDb();
    expect(mockDisk.key).toBe('ab'.repeat(32));
  });

  it('starts fresh when the key cannot open the store (a restored file without its Keystore key)', async () => {
    Object.assign(mockDisk, { key: 'cd'.repeat(32), exists: true });
    await expect(openSecureDb()).resolves.toBeDefined();
    expect(mockDisk.key).toBe('ab'.repeat(32));
    expect(mockDisk.open).toBe(1); // the failed handle was closed, only the working one stays open
  });

  it('refuses a build without SQLCipher and leaves nothing open', async () => {
    mockDisk.cipher = false;
    await expect(openSecureDb()).rejects.toThrow('sqlcipher_missing');
    expect(mockDisk.open).toBe(0);
  });
});
