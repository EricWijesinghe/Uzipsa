import { useEffect, useState } from 'react';

import { useApi } from '../app/api-context';

import type { BookingBoard } from '@desk/api';

// 예약은 통화처럼 서버가 알려 주지 않는다. 대기 화면이 보이는 동안 이 간격으로 다시 받는다.
export const BOARD_REFRESH_MS = 60_000;

// 상담사끼리 서로 보는 예약 수. 아직 받지 못했으면 null 이다.
// 다시 받다가 실패하면 앞서 받은 것을 그대로 둔다 — 곁에 두고 보는 숫자라 잠깐의 끊김으로 지우지 않는다.
export function useBookingBoard(): BookingBoard | null {
  const api = useApi();
  const [board, setBoard] = useState<BookingBoard | null>(null);

  useEffect(() => {
    const abort = new AbortController();
    const load = (): void => {
      api.bookings.board({ signal: abort.signal }).then(
        (loaded) => {
          if (!abort.signal.aborted) {
            setBoard(loaded);
          }
        },
        () => undefined,
      );
    };
    load();
    const timer = setInterval(load, BOARD_REFRESH_MS);
    return () => {
      abort.abort();
      clearInterval(timer);
    };
  }, [api]);

  return board;
}
