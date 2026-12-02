// 자동 업데이트. 새 버전은 뒤에서 받아 두고, 프로그램을 다시 시작할 때 적용한다.
export type UpdateState =
  // 새 버전이 없다(또는 자동 업데이트가 꺼져 있다 — 개발 중이거나, 받아 올 주소 없이 꾸린 설치본).
  | { readonly phase: 'idle' }
  | { readonly phase: 'downloading'; readonly version: string }
  // 다 받았다. 다시 시작하면 적용된다.
  | { readonly phase: 'ready'; readonly version: string };

export const NO_UPDATE: UpdateState = { phase: 'idle' };

const VERSION_MAX_LENGTH = 32;

export function isUpdateState(value: unknown): value is UpdateState {
  if (typeof value !== 'object' || value === null || !('phase' in value)) {
    return false;
  }
  if (value.phase === 'idle') {
    return true;
  }
  return (
    (value.phase === 'downloading' || value.phase === 'ready') &&
    'version' in value &&
    typeof value.version === 'string' &&
    value.version !== '' &&
    value.version.length <= VERSION_MAX_LENGTH
  );
}
