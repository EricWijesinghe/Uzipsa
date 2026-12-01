import { defineConfig } from 'vitest/config';

// 테스트는 작업 공간 뿌리에서 한 번에 돌린다. 도는 환경(node · 브라우저 흉내)이 다른 것끼리 프로젝트를 나눈다.
export default defineConfig({
  test: {
    projects: ['apps/desktop/vitest.config.{main,renderer}.ts', 'packages/api', 'packages/ui'],
  },
});
