import { createContext, use, useSyncExternalStore } from 'react';

// 창 폭에 따라 칸을 접는 기준. 스타일은 창의 data-bp 로 이 값을 본다.
export type Breakpoint = 'wide' | 'mid' | 'narrow' | 'compact';

const WIDE_MIN = 1320;
const MID_MIN = 900;
const NARROW_MIN = 720;

export function breakpointOf(width: number): Breakpoint {
  if (width >= WIDE_MIN) {
    return 'wide';
  }
  if (width >= MID_MIN) {
    return 'mid';
  }
  return width >= NARROW_MIN ? 'narrow' : 'compact';
}

function subscribe(onChange: () => void): () => void {
  window.addEventListener('resize', onChange);
  // 창이 가려져 있거나 숨어 있는 동안 크기가 바뀌면(로그인 창 ↔ 상담 창) resize 가 제때 오지 않을 수 있다.
  // 다시 보일 때 한 번 더 본다.
  document.addEventListener('visibilitychange', onChange);
  return () => {
    window.removeEventListener('resize', onChange);
    document.removeEventListener('visibilitychange', onChange);
  };
}

// 창을 끌어 늘이는 동안 계속 불리지만, 값(글자)이 같으면 다시 그리지 않는다.
export function useWindowBreakpoint(): Breakpoint {
  return useSyncExternalStore(subscribe, () => breakpointOf(window.innerWidth));
}

export const BreakpointContext = createContext<Breakpoint>('wide');

export function useBreakpoint(): Breakpoint {
  return use(BreakpointContext);
}
