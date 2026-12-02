import { useSyncExternalStore } from 'react';

import { useLiveStore } from '../live/live-context';

const listeners = new Set<() => void>();
let timer: ReturnType<typeof setInterval> | undefined;

// 보는 곳이 있는 동안만 1초마다 깨운다. 타이머는 하나를 같이 쓴다.
function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  timer ??= setInterval(() => {
    for (const each of listeners) {
      each();
    }
  }, 1000);
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) {
      clearInterval(timer);
      timer = undefined;
    }
  };
}

// 서버 시각으로 센 "지금". 1초마다 다시 그리게 한다 — 울린 지 몇 초인지 보이는 곳에서 쓴다.
export function useServerNow(): Date {
  const live = useLiveStore();
  useSyncExternalStore(subscribe, () => Math.floor(live.now().getTime() / 1000));
  // 그리는 순간의 시각을 그대로 준다. 초 아래를 버리고 주면 경과 시간이 1초 가까이 늦게 넘어간다.
  return live.now();
}
