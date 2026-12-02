import { Loader } from '@desk/ui';
import { useEffect, useRef, useState } from 'react';
import { Outlet } from 'react-router';

import { useAuthState } from '../app/auth-context';
import { useKeyphoneState } from '../keyphone/keyphone-context';
import { useLiveState } from '../live/live-context';

import { Rail } from './Rail';
import { ShellBars } from './ShellBars';
import { StatusBar } from './StatusBar';
import { TitleBar } from './TitleBar';
import { BreakpointContext, useWindowBreakpoint } from './breakpoint';
import { useShellShortcuts } from './use-shell-shortcuts';
import { useWindowTheme } from './use-window-theme';

import type { ReactElement } from 'react';

// 창의 틀: 제목 표시줄, 왼쪽 메뉴, 일하는 영역, 상태 표시줄. 화면마다 바뀌는 것은 일하는 영역뿐이다.
export function AppShell(): ReactElement {
  const state = useAuthState();
  const { connection } = useLiveState();
  const { link } = useKeyphoneState();
  const profile = state.status === 'signed-in' ? state.profile : null;
  const breakpoint = useWindowBreakpoint();
  const searchRef = useRef<HTMLInputElement>(null);
  const [ready, setReady] = useState(false);

  useShellShortcuts(searchRef);
  useWindowTheme();

  useEffect(() => {
    // 첫 화면은 움직임 없이 놓고, 한 번 그려진 뒤부터 움직임을 켠다.
    const frame = requestAnimationFrame(() => {
      setReady(true);
    });
    return () => {
      cancelAnimationFrame(frame);
    };
  }, []);

  return (
    <BreakpointContext value={breakpoint}>
      <div
        className="win"
        data-bp={breakpoint}
        data-platform={window.desktop.platform}
        data-ready={ready ? '' : undefined}
      >
        <div className="win__frame">
          <TitleBar profile={profile} keyphone={link} searchRef={searchRef} />
          <div className="win__body">
            <Rail />
            <main className="win__content">
              <ShellBars />
              {state.status === 'starting' && (
                <div className="win__starting">
                  <Loader />
                </div>
              )}
              {state.status === 'signed-in' && <Outlet />}
            </main>
          </div>
          <StatusBar profile={profile} connection={connection} keyphone={link} />
        </div>
      </div>
    </BreakpointContext>
  );
}
