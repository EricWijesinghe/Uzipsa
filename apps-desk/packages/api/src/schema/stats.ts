import { z } from 'zod';

import { integer, isoDate } from './primitives';

// 이번 달 예약이 많은 순이다. 예약이 없는 상담사도 0 으로 온다.
export const bookingBoardAgentSchema = z.object({
  userId: z.string(),
  userName: z.string(),
  today: integer,
  month: integer,
});

// 상담사끼리 서로 보는 예약 수. 오늘과 이번 달(monthFrom ~ today)이다.
// since 는 예약을 세기 시작한 날이고, null 이면 아직 셀 수 없어 agents 가 비어 있다.
export const bookingBoardSchema = z.object({
  today: isoDate,
  monthFrom: isoDate,
  since: isoDate.nullable(),
  agents: z.array(bookingBoardAgentSchema),
});
export type BookingBoard = z.infer<typeof bookingBoardSchema>;
export type BookingBoardAgent = z.infer<typeof bookingBoardAgentSchema>;
