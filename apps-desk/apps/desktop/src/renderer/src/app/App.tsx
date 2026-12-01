import { RouterProvider } from 'react-router';

import { LoginWindow } from '../login/LoginWindow';

import { useAuthState } from './auth-context';

import type { ReactElement } from 'react';
import type { createHashRouter } from 'react-router';

export interface AppProps {
  readonly router: ReturnType<typeof createHashRouter>;
}

// 로그인하지 않았으면 로그인 창, 그 밖에는 상담 창(틀 + 화면)이다. 같은 창이 모양만 바꾼다.
export function App({ router }: AppProps): ReactElement {
  const state = useAuthState();
  if (state.status === 'signed-out') {
    return <LoginWindow expired={state.expired} />;
  }
  return <RouterProvider router={router} />;
}
