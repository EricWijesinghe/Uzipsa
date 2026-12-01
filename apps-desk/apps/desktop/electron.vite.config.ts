import { resolve } from 'node:path';

import react from '@vitejs/plugin-react';
import { defineConfig } from 'electron-vite';
import { loadEnv } from 'vite';

import { contentSecurityPolicy, serverAddress } from './src/shared/server-address';

import type { Plugin } from 'vite';

// 빌드본의 화면에만 보안 정책을 넣는다. 개발 서버는 화면을 고치는 대로 바꿔 끼우느라
// 페이지 안에 스크립트를 직접 써넣는데, 정책이 있으면 그것까지 막힌다.
function contentSecurityPolicyTag(baseUrl: string): Plugin {
  return {
    name: 'content-security-policy',
    apply: 'build',
    transformIndexHtml: () => [
      {
        tag: 'meta',
        attrs: { 'http-equiv': 'Content-Security-Policy', content: contentSecurityPolicy(baseUrl) },
        injectTo: 'head-prepend',
      },
    ],
  };
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, import.meta.dirname, 'VITE_');
  return {
    main: {
      build: {
        // 설치본에는 node_modules 를 넣지 않는다. main 이 쓰는 것(업데이트 도구)까지 한 묶음에 넣는다.
        externalizeDeps: false,
      },
    },
    preload: {
      build: {
        // 샌드박스 안의 preload 는 다른 모듈을 require 하지 못하고 ESM 도 못 쓴다.
        // 의존성까지 한 파일의 CommonJS 로 묶는다.
        externalizeDeps: false,
        rolldownOptions: {
          output: { format: 'cjs' },
        },
      },
    },
    renderer: {
      // 화면이 둘이다: 상담 창과 울림 알림창.
      build: {
        rolldownOptions: {
          input: {
            index: resolve(import.meta.dirname, 'src/renderer/index.html'),
            popup: resolve(import.meta.dirname, 'src/renderer/popup.html'),
          },
        },
      },
      plugins: [react(), contentSecurityPolicyTag(serverAddress(env['VITE_API_BASE_URL']))],
      // 포트를 고정한다 — 서버가 허용할 개발 출처가 실행할 때마다 달라지지 않게. 관리자 웹은 5174 다.
      server: { port: 5173, strictPort: true },
    },
  };
});
