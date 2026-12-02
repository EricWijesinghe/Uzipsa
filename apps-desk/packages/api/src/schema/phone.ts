import { z } from 'zod';

// 내 키폰과 이어지려고 이 PC 가 센트릭스에 직접 로그인할 때 넣는 값. 받은 자리에서만 쓰고 어디에도 적어 두지 않는다.
export const phoneLoginSchema = z.object({
  number070: z.string(),
  password: z.string(),
});
export type PhoneLogin = z.infer<typeof phoneLoginSchema>;
