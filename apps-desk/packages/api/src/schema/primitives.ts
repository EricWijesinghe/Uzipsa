import { z } from 'zod';

import { parseServerDateTime } from '../time/server-time';

// zod 는 검사를 빠르게 하려고 실행 중에 함수를 만들어 쓰려 한다(eval). 화면의 보안 정책이 그것을 막고
// 막힐 때마다 위반으로 기록되므로, 처음부터 쓰지 않게 한다. 응답 크기가 작아 속도 차이는 없다.
z.config({ jitless: true });

// 서버의 LocalDateTime(한국 시간, 시간대 표시 없음) → Date.
export const serverDateTime = z.string().transform((text, context) => {
  const date = parseServerDateTime(text);
  if (date === null) {
    context.issues.push({ code: 'custom', message: '서버 시각 형식이 아니다', input: text });
    return z.NEVER;
  }
  return date;
});

// 서버의 LocalDate. 달력의 하루를 가리키므로 Date 로 바꾸지 않고 "2026-11-10" 그대로 쓴다.
export const isoDate = z.iso.date();

// 서버의 int · long. ID, 건수, 원 단위 금액, 초.
export const integer = z.int();

// 응답은 받기만 한다. 본문이 없는 요청(삭제 · 로그아웃)은 무엇이 오든 버린다.
export const nothing = z.unknown().transform(() => undefined);

const pageShape = {
  currentPage: integer,
  totalPages: integer,
  totalElements: integer,
  size: integer,
  first: z.boolean(),
  last: z.boolean(),
  hasNext: z.boolean(),
  hasPrevious: z.boolean(),
};

export function pageOf<Item extends z.ZodType>(
  item: Item,
): z.ZodObject<typeof pageShape & { content: z.ZodArray<Item> }> {
  return z.object({ ...pageShape, content: z.array(item) });
}

export type Page<Item> = z.infer<z.ZodObject<typeof pageShape>> & { content: Item[] };
