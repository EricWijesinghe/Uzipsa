import { createApi } from '@desk/api';

import { serverAddress } from '../../../shared/server-address';

import type { Api } from '@desk/api';

// 이 창 하나가 서버와의 세션을 가진다. 다른 창(울림 알림창)은 서버를 직접 부르지 않고 이 창이 받은 것을 넘겨받는다 —
// 창마다 세션을 만들면 서로의 토큰 갱신이 재사용으로 잡혀 모든 세션이 끊긴다.
export function createDesktopApi(): Api {
  return createApi({
    baseUrl: serverAddress(import.meta.env['VITE_API_BASE_URL']),
    // 갱신 토큰은 main 이 운영체제의 보안 저장소로 암호화해 둔다. 화면은 값을 넘기고 받기만 한다.
    refreshTokenStore: {
      load: async () => window.desktop.loadRefreshToken(),
      save: async (refreshToken) => window.desktop.saveRefreshToken(refreshToken),
      clear: async () => window.desktop.clearRefreshToken(),
    },
  });
}
