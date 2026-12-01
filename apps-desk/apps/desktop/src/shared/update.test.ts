import { describe, expect, it } from 'vitest';

import { isUpdateState } from './update';

describe('업데이트 상태의 모양', () => {
  it('새 버전이 없음 · 받는 중 · 다 받음을 받는다', () => {
    expect(isUpdateState({ phase: 'idle' })).toBe(true);
    expect(isUpdateState({ phase: 'downloading', version: '0.2.0' })).toBe(true);
    expect(isUpdateState({ phase: 'ready', version: '0.2.0' })).toBe(true);
  });

  it('버전이 없거나 글자가 아니거나 터무니없이 길면 받지 않는다. 모르는 상태도 받지 않는다', () => {
    for (const value of [
      { phase: 'ready' },
      { phase: 'ready', version: '' },
      { phase: 'downloading', version: 2 },
      { phase: 'ready', version: '1'.repeat(33) },
      { phase: 'failed' },
      {},
      null,
      'ready',
    ]) {
      expect(isUpdateState(value)).toBe(false);
    }
  });
});
