// 다시 붙어 보기까지. 못 붙을수록 길어진다 — 안 되는 로그인을 센트릭스에 촘촘히 되풀이하지 않는다.
const RETRY_DELAYS_MS = [2_000, 5_000, 10_000, 30_000] as const;
const LONGEST_RETRY_DELAY_MS = 60_000;
// 붙은 뒤 이만큼 붙어 있었으면 멀쩡한 연결이었다. 그 전에 끊기면 붙자마자 끊긴 것으로 센다.
export const STEADY_MS = 60_000;
// 붙자마자 끊기기를 연달아 이만큼 하면 다시 붙지 않는다. 같은 키폰에 다른 프로그램이 붙어 있으면 서로 밀어내는데,
// 붙을 때마다 기다리는 시간이 처음으로 돌아가 2초마다 다시 로그인하기를 끝없이 되풀이하게 된다.
// 다른 프로그램이 얼마 만에 다시 붙는지는 실제 자리에서 봐야 안다 — 위의 시간보다 느리면 이 기준에 걸리지 않는다.
export const UNSTEADY_DROPS = 3;

// 다른 프로그램이 키폰을 쓰고 있을 때 다시 붙어 보는 간격. 그 프로그램이 나가야 붙을 수 있으니 서두르지 않는다.
// 처음 얼마 동안은 1분마다(방금 끈 사람이 오래 기다리지 않게), 그 뒤로는 5분마다(종일 켜 둔 자리에서 하루 내내 두드리지 않게).
const OCCUPIED_RETRY_MS = 60_000;
const OCCUPIED_SLOW_RETRY_MS = 300_000;
const OCCUPIED_QUICK_TRIES = 10;

export function occupiedRetryDelay(tries: number): number {
  return tries < OCCUPIED_QUICK_TRIES ? OCCUPIED_RETRY_MS : OCCUPIED_SLOW_RETRY_MS;
}

// 끊긴 키폰에 얼마 뒤 다시 붙어 볼지, 그만 붙어 볼 때인지를 센다.
export interface ReconnectPace {
  // 처음부터 다시 센다.
  readonly reset: () => void;
  readonly connected: () => void;
  // 붙어 있다가 끊겼다. 붙자마자 끊기기를 되풀이한 것이면 참이다.
  readonly dropped: () => boolean;
  // 이번에 못 붙은 뒤 다음 시도까지 기다릴 시간.
  readonly nextDelay: () => number;
}

export function createReconnectPace(): ReconnectPace {
  let failures = 0;
  let steady = false;
  let earlyDrops = 0;
  let steadyTimer: ReturnType<typeof setTimeout> | undefined;

  return {
    reset: () => {
      clearTimeout(steadyTimer);
      failures = 0;
      earlyDrops = 0;
    },
    connected: () => {
      failures = 0;
      steady = false;
      clearTimeout(steadyTimer);
      steadyTimer = setTimeout(() => {
        steady = true;
      }, STEADY_MS);
    },
    dropped: () => {
      clearTimeout(steadyTimer);
      // 사이에 붙지 못한 시도가 끼어도 이어서 센다. 멀쩡히 붙어 있던 연결이 끊긴 것이면 처음부터 다시 센다.
      earlyDrops = steady ? 0 : earlyDrops + 1;
      return earlyDrops >= UNSTEADY_DROPS;
    },
    nextDelay: () => {
      const delay = RETRY_DELAYS_MS[failures] ?? LONGEST_RETRY_DELAY_MS;
      failures += 1;
      return delay;
    },
  };
}
