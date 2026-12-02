// 갱신 토큰을 어디에 두는지는 앱이 정한다(상담사 프로그램은 Windows 보안 저장소, 관리자 웹은 탭 저장소).
// 접근 토큰은 저장하지 않는다 — 메모리에만 두고, 다시 켜면 갱신 토큰으로 새로 받는다.
export interface RefreshTokenStore {
  readonly load: () => Promise<string | null>;
  readonly save: (refreshToken: string) => Promise<void>;
  readonly clear: () => Promise<void>;
}

// 저장하지 않는 보관소. 창을 닫으면 로그인이 풀린다. 테스트와, 저장소를 붙이기 전의 화면이 쓴다.
export function createMemoryTokenStore(initial: string | null = null): RefreshTokenStore {
  let stored = initial;
  return {
    load: async () => Promise.resolve(stored),
    save: async (refreshToken) => {
      stored = refreshToken;
      return Promise.resolve();
    },
    clear: async () => {
      stored = null;
      return Promise.resolve();
    },
  };
}
