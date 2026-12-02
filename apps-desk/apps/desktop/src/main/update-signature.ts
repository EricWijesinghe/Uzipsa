import { createHash, createPublicKey, verify } from 'node:crypto';
import { createReadStream } from 'node:fs';

// 새 버전은 서명이 맞아야 깐다. 서명 키는 사장님(개발자)이 PC 밖에 보관하고, 설치본에는 공개 키만 들어간다.
// 서버가 털려도(업데이트 정보 · 설치 파일을 바꿔치기해도) 서명이 맞지 않으면 아무 PC 에도 깔리지 않는다.
// 서명하는 쪽: apps-desk/scripts/sign-update.mjs. 두 쪽이 같은 글을 서명 · 검사해야 한다.

export const UPDATE_SIGNATURE_CONTEXT = 'uzipsa-desk-update/v1';

// 서버가 내주는 서명된 새 버전 정보(/v1/desk/update/manifest).
export interface SignedRelease {
  readonly version: string;
  // 설치 파일의 SHA-512, base64(업데이트 도구의 latest.yml 과 같은 표기).
  readonly sha512: string;
  // 위 두 값을 서명한 Ed25519 서명, base64.
  readonly signature: string;
}

const VERSION = /^\d{1,4}\.\d{1,4}\.\d{1,6}$/u;
const SHA512_BASE64 = /^[A-Za-z0-9+/]{86}==$/u;
const ED25519_SIGNATURE_BASE64 = /^[A-Za-z0-9+/]{86}==$/u;

// 서명하는 글: 용도 · 버전 · 설치 파일 해시를 한 줄씩. 용도를 넣어 다른 데 쓴 서명을 여기 가져다 쓰지 못하게 한다.
export function signedMessage(version: string, sha512: string): Buffer {
  return Buffer.from(`${UPDATE_SIGNATURE_CONTEXT}\n${version}\n${sha512}\n`, 'utf8');
}

export function parseSignedRelease(value: unknown): SignedRelease | null {
  if (typeof value !== 'object' || value === null) {
    return null;
  }
  const { version, sha512, signature } = value as Record<string, unknown>;
  if (
    typeof version !== 'string' ||
    typeof sha512 !== 'string' ||
    typeof signature !== 'string' ||
    !VERSION.test(version) ||
    !SHA512_BASE64.test(sha512) ||
    !ED25519_SIGNATURE_BASE64.test(signature)
  ) {
    return null;
  }
  return { version, sha512, signature };
}

// publicKey: Ed25519 공개 키(SPKI DER, base64). 키가 깨져 있으면 맞지 않은 것으로 본다.
export function verifyRelease(release: SignedRelease, publicKey: string): boolean {
  try {
    const key = createPublicKey({
      key: Buffer.from(publicKey, 'base64'),
      format: 'der',
      type: 'spki',
    });
    if (key.asymmetricKeyType !== 'ed25519') {
      return false;
    }
    return verify(
      null,
      signedMessage(release.version, release.sha512),
      key,
      Buffer.from(release.signature, 'base64'),
    );
  } catch {
    return false;
  }
}

export async function fileSha512(file: string): Promise<string> {
  const hash = createHash('sha512');
  for await (const chunk of createReadStream(file)) {
    hash.update(chunk as Buffer);
  }
  return hash.digest('base64');
}

export type DownloadCheck =
  // sha512: 확인한 파일의 해시. 깔기 직전에 파일을 다시 해시해 이 값과 맞춘다.
  | { readonly ok: true; readonly sha512: string }
  | {
      readonly ok: false;
      readonly reason: 'no-key' | 'no-manifest' | 'bad-signature' | 'other-version' | 'other-file';
    };

export interface DownloadCheckInput {
  // 빌드할 때 넣은 공개 키. 비어 있으면(CI 의 서명 없는 개발 빌드) 아무것도 깔지 않는다.
  readonly publicKey: string;
  readonly manifest: unknown;
  // 업데이트 도구가 받은 버전과 파일.
  readonly version: string;
  readonly file: string;
  readonly hashFile?: ((file: string) => Promise<string>) | undefined;
}

// 받아 둔 설치 파일을 깔아도 되는가: 서명이 맞고, 서명한 버전 · 해시가 받은 파일과 같아야 한다.
export async function checkDownloaded(input: DownloadCheckInput): Promise<DownloadCheck> {
  if (input.publicKey.trim() === '') {
    return { ok: false, reason: 'no-key' };
  }
  const release = parseSignedRelease(input.manifest);
  if (release === null) {
    return { ok: false, reason: 'no-manifest' };
  }
  if (!verifyRelease(release, input.publicKey.trim())) {
    return { ok: false, reason: 'bad-signature' };
  }
  if (release.version !== input.version) {
    return { ok: false, reason: 'other-version' };
  }
  const actual = await (input.hashFile ?? fileSha512)(input.file);
  return actual === release.sha512
    ? { ok: true, sha512: actual }
    : { ok: false, reason: 'other-file' };
}

// 설치본이고 서명 키를 넣어 빌드했을 때만 새 버전을 찾는다. CI 의 개발용 설치본은 키가 없어 찾지도 않는다 —
// 깔 수 없는 것을 받아 둘 까닭이 없다.
export function canUpdate(packaged: boolean, publicKey: string): boolean {
  return packaged && publicKey !== '';
}
