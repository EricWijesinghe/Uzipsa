const STORAGE_KEY = 'counselor.login.remembered-id';

// "아이디 기억"을 켜고 로그인한 아이디. 비밀번호는 어디에도 두지 않는다.
export function readRememberedId(): string {
  try {
    return window.localStorage.getItem(STORAGE_KEY) ?? '';
  } catch {
    return '';
  }
}

export function storeRememberedId(loginId: string | null): void {
  try {
    if (loginId === null) {
      window.localStorage.removeItem(STORAGE_KEY);
    } else {
      window.localStorage.setItem(STORAGE_KEY, loginId);
    }
  } catch {
    // 저장이 막혀도 로그인은 된다. 다음에 아이디를 다시 적을 뿐이다.
  }
}
