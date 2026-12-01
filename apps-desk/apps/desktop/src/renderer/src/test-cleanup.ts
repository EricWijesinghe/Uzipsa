const cleanups: (() => void)[] = [];

// 테스트 하나가 끝날 때 치울 것을 적어 둔다(붙어 있는 실시간 연결 등).
export function onTestEnd(cleanup: () => void): void {
  cleanups.push(cleanup);
}

export function runTestCleanups(): void {
  for (const cleanup of cleanups.splice(0)) {
    cleanup();
  }
}
