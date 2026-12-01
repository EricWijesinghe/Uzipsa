import { defineProject } from 'vitest/config';

// 브라우저 흉내 없이 node 에서 돌린다 — 이 패키지가 DOM 에 기대지 않는다는 것을 테스트가 같이 지킨다.
export default defineProject({
  test: {
    name: 'api',
    environment: 'node',
    include: ['src/**/*.test.ts'],
  },
});
