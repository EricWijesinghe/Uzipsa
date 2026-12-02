import { useEffect } from 'react';
import { useNavigate } from 'react-router';

import { SHELL_PAGES } from './pages';

import type { RefObject } from 'react';

// Ctrl+K 검색 칸으로, Ctrl+1~3 화면 이동. 어느 칸에 초점이 있든 듣는다.
export function useShellShortcuts(searchRef: RefObject<HTMLInputElement | null>): void {
  const navigate = useNavigate();

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent): void => {
      // macOS(개발용)에서는 Ctrl 자리를 Command 가 맡는다.
      if (!(event.ctrlKey || event.metaKey) || event.altKey || event.shiftKey) {
        return;
      }
      if (event.key.toLowerCase() === 'k') {
        event.preventDefault();
        searchRef.current?.focus();
        searchRef.current?.select();
        return;
      }
      const page = SHELL_PAGES.find((candidate) => candidate.digit === event.key);
      if (page !== undefined) {
        event.preventDefault();
        void navigate(page.path);
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [navigate, searchRef]);
}
