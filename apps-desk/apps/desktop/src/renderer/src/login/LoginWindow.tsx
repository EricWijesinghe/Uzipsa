import { Icon, PRODUCT_NAME, t } from '@desk/ui';

import { useWindowTheme } from '../shell/use-window-theme';

import { LoginForm } from './LoginForm';

import type { ReactElement } from 'react';

export interface LoginWindowProps {
  readonly expired: boolean;
}

// 로그인 창. 작고 크기가 고정된 창이라 메뉴도 상태 표시줄도 없다: 제목 표시줄과 입력뿐이다.
// 직원 계정은 콘솔에서 관리자가 만든다 — 데스크에는 가입 신청이 없다.
export function LoginWindow({ expired }: LoginWindowProps): ReactElement {
  useWindowTheme();

  return (
    <div className="win win--login" data-bp="compact" data-platform={window.desktop.platform}>
      <div className="win__frame">
        <header className="titlebar">
          <div className="titlebar__app">
            <span className="appicon" aria-hidden="true">
              <Icon name="phone" size={12} />
            </span>
            <span className="titlebar__name">{t(PRODUCT_NAME)}</span>
          </div>
        </header>
        <main className="login">
          <LoginForm expired={expired} />
        </main>
      </div>
    </div>
  );
}
