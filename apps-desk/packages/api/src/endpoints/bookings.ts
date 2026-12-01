import { bookingBoardSchema } from '../schema/stats';

import type { CallOptions, HttpClient } from '../http/client';
import type { BookingBoard } from '../schema/stats';

export interface BookingsApi {
  // 상담사끼리 서로 보는 예약 수(오늘 · 이번 달). 관리자가 아니어도 부른다.
  readonly board: (options?: CallOptions) => Promise<BookingBoard>;
}

export function createBookingsApi(http: HttpClient): BookingsApi {
  return {
    board: async (options) => http.get('/v1/desk/booking-board', bookingBoardSchema, options),
  };
}
