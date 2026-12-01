import { z } from 'zod';

import { integer } from './primitives';

// 상담사가 고르는 목록에 쓰는 켜진 브랜드 · 지역 · 유입 경로.
export const brandSchema = z.object({
  id: integer,
  name: z.string(),
});
export type Brand = z.infer<typeof brandSchema>;

// 지역은 우집사의 regions.code(영문 소문자)가 id 다.
export const regionSchema = z.object({
  id: z.string(),
  name: z.string(),
});
export type Region = z.infer<typeof regionSchema>;

export const inflowSourceSchema = z.object({
  id: integer,
  name: z.string(),
});
export type InflowSource = z.infer<typeof inflowSourceSchema>;

// 상담사가 메모에 눌러 넣는 말. 관리자가 정한 순서대로 온다. 번호는 태그를 바꿔도 같은 이름이면 그대로다.
export const quickTagSchema = z.object({
  id: integer,
  name: z.string(),
});
export type QuickTag = z.infer<typeof quickTagSchema>;
