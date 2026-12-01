import { useLiveState, useLiveStore } from './live-context';

// 서버 시각으로 본 지금. 서버 시각을 알게 되면(연결되면) 다시 그리게 한다 —
// 그 전에는 PC 시계로 세므로, PC 가 서버와 다른 날을 가리키면 "오늘"이 어긋나 보인다.
export function useSyncedNow(): Date {
  useLiveState();
  return useLiveStore().now();
}
