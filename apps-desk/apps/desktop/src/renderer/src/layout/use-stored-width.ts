import { useCallback, useState } from 'react';

export interface WidthRange {
  readonly min: number;
  readonly max: number;
  readonly initial: number;
}

export interface StoredWidth {
  readonly width: number;
  // 끄는 동안의 너비를 보인다. 저장하지 않는다.
  readonly preview: (width: number) => void;
  // 끌기를 마쳤을 때 저장한다.
  readonly commit: (width: number) => void;
  // 처음 너비로 돌리고 저장한 것을 지운다.
  readonly reset: () => void;
}

function clamp(width: number, range: WidthRange): number {
  return Math.min(range.max, Math.max(range.min, Math.round(width)));
}

// 저장소를 못 쓰거나 값이 깨져 있어도 화면은 떠야 한다. 그때는 처음 너비다.
function readWidth(key: string, range: WidthRange): number {
  try {
    const stored = Number(window.localStorage.getItem(key));
    return Number.isFinite(stored) && stored > 0 ? clamp(stored, range) : range.initial;
  } catch {
    return range.initial;
  }
}

// 칸 너비를 기억한다. 다음에 켰을 때도 끌어 둔 너비로 뜬다.
export function useStoredWidth(key: string, range: WidthRange): StoredWidth {
  const { min, max, initial } = range;
  const [width, setWidth] = useState(() => readWidth(key, range));

  const preview = useCallback(
    (next: number) => {
      setWidth(clamp(next, { min, max, initial }));
    },
    [min, max, initial],
  );
  const commit = useCallback(
    (next: number) => {
      const clamped = clamp(next, { min, max, initial });
      setWidth(clamped);
      try {
        window.localStorage.setItem(key, String(clamped));
      } catch {
        // 저장이 막혀도 이번에는 끌어 둔 너비로 보인다.
      }
    },
    [key, min, max, initial],
  );
  const reset = useCallback(() => {
    setWidth(initial);
    try {
      window.localStorage.removeItem(key);
    } catch {
      // 지우지 못해도 이번에는 처음 너비로 보인다.
    }
  }, [key, initial]);

  return { width, preview, commit, reset };
}
