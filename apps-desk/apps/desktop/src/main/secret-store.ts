import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';

// 운영체제의 보안 저장소(Windows 는 사용자 계정에 묶인 DPAPI)로 암호화 · 복호화한다.
export interface SecretCrypto {
  readonly isAvailable: () => Promise<boolean>;
  readonly encrypt: (text: string) => Promise<Buffer>;
  // reEncrypt 가 참이면 운영체제의 키가 바뀐 것이다. 푼 값을 새 키로 다시 암호화해 둬야 한다.
  readonly decrypt: (
    data: Buffer,
  ) => Promise<{ readonly text: string; readonly reEncrypt: boolean }>;
}

export interface SecretStore {
  readonly load: () => Promise<string | null>;
  readonly save: (secret: string) => Promise<void>;
  readonly clear: () => void;
}

// 갱신 토큰을 암호화해 파일 하나에 둔다. 다른 PC 나 다른 Windows 계정으로 옮겨 간 파일은 풀리지 않는다.
// 암호화할 수 없는 환경에서는 저장하지 않는다 — 평문으로 남기느니 다음에 다시 로그인하게 한다.
export function createSecretStore(file: string, crypto: SecretCrypto): SecretStore {
  function clear(): void {
    rmSync(file, { force: true });
  }

  async function save(secret: string): Promise<void> {
    if (!(await crypto.isAvailable())) {
      clear();
      return;
    }
    const encrypted = await crypto.encrypt(secret);
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, encrypted);
  }

  return {
    clear,
    save,
    load: async () => {
      try {
        if (!(await crypto.isAvailable())) {
          return null;
        }
        const { text, reEncrypt } = await crypto.decrypt(readFileSync(file));
        if (text === '') {
          return null;
        }
        if (reEncrypt) {
          await save(text);
        }
        return text;
      } catch {
        // 파일이 없거나, 깨졌거나, 이 계정의 것이 아니다. 어느 쪽이든 로그인부터 다시 한다.
        return null;
      }
    },
  };
}
