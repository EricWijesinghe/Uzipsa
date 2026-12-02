import { z } from 'zod';

import { integer } from './primitives';

export const USER_ROLES = ['ADMIN', 'AGENT'] as const;
export const userRoleSchema = z.enum(USER_ROLES);
export type UserRole = z.infer<typeof userRoleSchema>;

// 나에게 배정된 켜진 키폰. 내선 번호는 센트릭스에서 읽어 온 값이라 비어 있을 수 있다.
export const myPhoneSchema = z.object({
  id: integer,
  number070: z.string(),
  exten: z.string().nullable(),
  label: z.string(),
});
export type MyPhone = z.infer<typeof myPhoneSchema>;

// 직원 id 는 우집사 서버의 UUID 다. loginId 는 로그인에 쓰는 이메일이다.
export const myProfileSchema = z.object({
  id: z.string(),
  loginId: z.string(),
  name: z.string(),
  role: userRoleSchema,
  phones: z.array(myPhoneSchema),
});
export type MyProfile = z.infer<typeof myProfileSchema>;

// 통화의 받은 사람으로 고를 수 있는 사람. 그만둔 사람(active 가 false)도 지난 통화를 받았을 수 있어 같이 온다.
// 사용 중인 사람이 먼저, 그 안에서 이름순으로 온다.
export const userSummarySchema = z.object({
  id: z.string(),
  name: z.string(),
  active: z.boolean(),
});
export type UserSummary = z.infer<typeof userSummarySchema>;
