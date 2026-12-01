import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { createSecretStore } from './secret-store';

import type { SecretCrypto } from './secret-store';

// 실제 보안 저장소 대신 앞에 키 이름을 붙이는 것으로 흉내 낸다. 파일에 키 이름이 보이면 암호화를 거친 것이다.
// 옛 키(old:)로 잠근 값은 풀리되 "새 키로 다시 잠가라"는 표시가 함께 온다.
function fakeCrypto(available: boolean): SecretCrypto {
  return {
    isAvailable: async () => Promise.resolve(available),
    encrypt: async (text) => Promise.resolve(Buffer.from(`new:${text}`, 'utf8')),
    decrypt: async (data) => {
      const [key, text] = data.toString('utf8').split(':');
      if ((key !== 'new' && key !== 'old') || text === undefined) {
        return Promise.reject(new Error('풀 수 없는 값'));
      }
      return Promise.resolve({ text, reEncrypt: key === 'old' });
    },
  };
}

describe('갱신 토큰 보관', () => {
  let directory = '';
  let file = '';

  beforeEach(() => {
    directory = mkdtempSync(join(tmpdir(), 'desk-secret-'));
    file = join(directory, 'nested', 'session.bin');
  });

  afterEach(() => {
    rmSync(directory, { recursive: true, force: true });
  });

  it('암호화해서 저장하고, 다시 읽으면 원래 값이 나온다', async () => {
    const store = createSecretStore(file, fakeCrypto(true));

    await store.save('refresh-token-value');

    expect(readFileSync(file, 'utf8')).toBe('new:refresh-token-value');
    await expect(store.load()).resolves.toBe('refresh-token-value');
  });

  it('저장한 적이 없으면 null 이다', async () => {
    await expect(createSecretStore(file, fakeCrypto(true)).load()).resolves.toBeNull();
  });

  it('지우면 파일이 없어지고, 없는 것을 지워도 괜찮다', async () => {
    const store = createSecretStore(file, fakeCrypto(true));
    await store.save('refresh-token-value');

    store.clear();
    store.clear();

    await expect(store.load()).resolves.toBeNull();
    expect(() => readFileSync(file)).toThrow(/ENOENT/);
  });

  it('풀 수 없는 파일(다른 PC · 다른 계정의 것, 깨진 것)은 없는 것으로 친다', async () => {
    const store = createSecretStore(file, fakeCrypto(true));
    await store.save('refresh-token-value');
    writeFileSync(file, 'broken');

    await expect(store.load()).resolves.toBeNull();
  });

  it('운영체제의 키가 바뀌었으면 읽으면서 새 키로 다시 잠가 둔다', async () => {
    const store = createSecretStore(file, fakeCrypto(true));
    await store.save('placeholder');
    writeFileSync(file, 'old:refresh-token-value');

    await expect(store.load()).resolves.toBe('refresh-token-value');
    expect(readFileSync(file, 'utf8')).toBe('new:refresh-token-value');
  });

  it('암호화할 수 없는 환경에서는 평문으로 남기지 않는다: 저장하지 않고, 있던 것도 지운다', async () => {
    await createSecretStore(file, fakeCrypto(true)).save('refresh-token-value');
    const store = createSecretStore(file, fakeCrypto(false));

    await expect(store.load()).resolves.toBeNull();

    await store.save('another-token');

    expect(() => readFileSync(file)).toThrow(/ENOENT/);
  });
});
