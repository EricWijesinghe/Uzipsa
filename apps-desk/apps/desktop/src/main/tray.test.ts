import { setLang } from '@desk/ui/i18n';
import { describe, expect, it, vi } from 'vitest';

import { trayTooltip } from './tray';

// 아이콘을 실제로 올리는 부분은 Electron 안에서만 돈다. 여기서는 글만 본다.
vi.mock(import('electron'), () => ({}));

describe('알림 영역 아이콘의 글', () => {
  it('연결 전에는 프로그램 이름만 보인다', () => {
    expect(trayTooltip('idle')).toBe('상담 데스크');
  });

  it('연결 상태를 이름 뒤에 붙인다', () => {
    expect(trayTooltip('online')).toBe('상담 데스크 · 연결됨');
    expect(trayTooltip('reconnecting')).toBe('상담 데스크 · 다시 연결하는 중');
    expect(trayTooltip('offline')).toBe('상담 데스크 · 연결 끊김');
  });

  it('영어를 고르면 영어로 적는다', () => {
    setLang('en');
    try {
      expect(trayTooltip('online')).toBe('Counsel Desk · Connected');
    } finally {
      setLang('ko');
    }
  });
});
