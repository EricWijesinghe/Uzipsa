export interface ServerClock {
  // 서버가 준 "지금"을 받을 때마다 부른다. 가장 최근 값이 이긴다.
  readonly sync: (serverNow: Date) => void;
  readonly now: () => Date;
  readonly offsetMs: () => number;
}

// PC 시계가 서버와 다르면 "울린 지 몇 초"나 목록에서 빠지는 시점이 그만큼 어긋난다.
// 서버가 실시간 목록 응답과 WebSocket 메시지에 실어 주는 시각으로 차이를 재 두고, 화면은 이 시계로 "지금"을 읽는다.
// 응답이 오는 데 걸린 시간만큼은 오차로 남는다(초 단위 표시에는 문제없는 크기).
export function createServerClock(localNow: () => number = () => Date.now()): ServerClock {
  let offset = 0;
  return {
    sync: (serverNow) => {
      offset = serverNow.getTime() - localNow();
    },
    now: () => new Date(localNow() + offset),
    offsetMs: () => offset,
  };
}
