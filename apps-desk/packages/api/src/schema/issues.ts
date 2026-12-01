import type { z } from 'zod';

// 어긋난 자리(경로)만 남긴다. 값은 싣지 않는다 — 오류 글에 고객 번호나 토큰이 딸려 가지 않게.
export function describeIssues(error: z.ZodError): string {
  return error.issues
    .slice(0, 5)
    .map((issue) => `${issue.path.join('.')}: ${issue.code}`)
    .join(', ');
}
