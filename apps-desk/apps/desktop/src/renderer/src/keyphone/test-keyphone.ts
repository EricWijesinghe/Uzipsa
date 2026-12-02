import { createTestApp } from '../test-app';

import type { TestApp } from '../test-app';
import type { RecordedRequest } from '@desk/api/testing';

export const LOGIN_INFO = '/v1/desk/phones/11/centrex-login';
export const PROGRAM = '/v1/desk/phones/11/program';
export const ANSWERED = '/v1/desk/signals/answered';
export const ENDED = '/v1/desk/signals/ended';

// 서버에 닿기까지 약속(Promise)을 여러 번 거친다. 시간을 흘리는 쪽(가짜 타이머)이 한 번 돌 때마다 한 단계씩 풀린다.
const TURNS = 8;

async function settle(pass: (ms: number) => Promise<unknown>, left: number): Promise<void> {
  if (left > 0) {
    await pass(0);
    await settle(pass, left - 1);
  }
}

// 시간을 흘리고, 그 사이 서버에 다녀오는 일이 다 풀릴 때까지 기다린다.
export async function turns(pass: (ms: number) => Promise<unknown>, ms = 0): Promise<void> {
  await pass(ms);
  await settle(pass, TURNS);
}

// 김상담(자리 2 = 키폰 11)이 로그인한 앱. 화면은 그리지 않는다. 가짜 타이머를 켠 뒤에 부른다.
export async function signedIn(pass: (ms: number) => Promise<unknown>): Promise<TestApp> {
  const app = createTestApp();
  await app.auth.start();
  await turns(pass);
  return app;
}

export function requestsTo(app: TestApp, method: string, path: string): RecordedRequest[] {
  return app.server.requests.filter(
    (request) => request.method === method && request.path === path,
  );
}
