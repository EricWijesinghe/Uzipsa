import { DESK_PATH } from '../shell/pages';

import type { AuthStore } from './auth-store';

// 로그인이 풀리면 주소를 상담 화면으로 돌린다. 주소에는 검색어 · 날짜가 실려 있어서, 그대로 두면
// 화면의 저장소를 비워도 다음에 로그인한 사람에게 앞사람이 찾던 것이 되살아난다.
export function resetRouteOnSignOut(auth: AuthStore, goTo: (path: string) => void): () => void {
  return auth.subscribe(() => {
    if (auth.getState().status === 'signed-out') {
      goTo(DESK_PATH);
    }
  });
}
