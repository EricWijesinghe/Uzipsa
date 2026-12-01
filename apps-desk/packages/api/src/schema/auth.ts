import { z } from 'zod';

// 우집사 서버의 토큰 응답(/v1/auth/staff/login · /login/verify · /refresh). 접근 토큰의 남은 시간은 토큰 안의 exp 로 안다.
// subject 는 로그인한 직원의 id 다 — 실시간 연결에서 내 자리에 온 울림만 고를 때 쓴다.
export const tokenPairSchema = z.object({
  accessToken: z.string().min(1),
  refreshToken: z.string().min(1),
  role: z.string(),
  subject: z.string(),
});
export type TokenPair = z.infer<typeof tokenPairSchema>;

// 비밀번호가 맞았는데 2단계 인증이 남았다. methods 에 totp 가 있어야 데스크에서 마칠 수 있다.
// enrol 이면 아직 인증 수단이 없어 콘솔에서 먼저 설정해야 한다.
export const mfaRequiredSchema = z.object({
  mfaRequired: z.literal(true),
  mfaToken: z.string().min(1),
  methods: z.array(z.string()),
  enrol: z.boolean(),
});
export type MfaRequired = z.infer<typeof mfaRequiredSchema>;

export const staffLoginResultSchema = z.union([mfaRequiredSchema, tokenPairSchema]);
