import { t } from '@desk/ui';
import { useEffect } from 'react';

import { useDeskStores } from './desk-context';
import { useCopy } from './use-copy';

import type { CallTab } from './call-tabs-store';

type Shortcut = 'next-tab' | 'previous-tab' | 'close-tab' | 'copy-number';

function shortcutOf(event: KeyboardEvent): Shortcut | null {
  // 탭 넘기기는 macOS 에서도 Ctrl 이다. 나머지는 macOS(개발용)에서 Command 가 Ctrl 자리를 맡는다.
  if (event.ctrlKey && event.key === 'Tab') {
    return event.shiftKey ? 'previous-tab' : 'next-tab';
  }
  if (!(event.ctrlKey || event.metaKey) || event.altKey) {
    return null;
  }
  const key = event.key.toLowerCase();
  if (key === 'w' && !event.shiftKey) {
    return 'close-tab';
  }
  return key === 'c' && event.shiftKey ? 'copy-number' : null;
}

function numberOf(tab: CallTab): string | null {
  const call = tab.kind === 'live' ? tab.mine.card : (tab.detail ?? tab.summary);
  return call?.callerNumber ?? null;
}

// 상담 화면의 단축키. 어느 칸에 초점이 있든 듣는다.
// Ctrl+W 앞에 나온 탭 닫기 · Ctrl+Tab 다음 탭(Shift 와 함께면 이전 탭) · Ctrl+Shift+C 번호 복사.
export function useDeskShortcuts(): void {
  const { tabs } = useDeskStores();
  const copy = useCopy();

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent): void => {
      const shortcut = shortcutOf(event);
      const { tabs: open, activeId } = tabs.getState();
      const active = open.find((tab) => tab.callId === activeId);
      if (shortcut === null || active === undefined) {
        return;
      }
      const number = numberOf(active);
      if (shortcut === 'copy-number' && number === null) {
        return;
      }
      event.preventDefault();
      if (shortcut === 'close-tab') {
        tabs.close(active.callId);
      } else if (shortcut === 'copy-number' && number !== null) {
        copy(number, t('번호를 복사했어요'));
      } else {
        tabs.step(shortcut === 'previous-tab' ? -1 : 1);
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [tabs, copy]);
}
