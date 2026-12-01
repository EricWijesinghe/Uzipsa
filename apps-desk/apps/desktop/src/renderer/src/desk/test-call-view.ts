import { json, serverResponses } from '@desk/api/testing';
import { act } from 'react';

import { setUpDeskApp } from './test-desk';

import type { TestApp } from '../test-app';
import type { DeskAppOptions } from './test-desk';

export const DETAIL_101 = '/v1/desk/calls/101';

// 상담 화면까지 있는 앱. 지난 통화 101 의 상세는 견본으로 답한다. 그려서 켜는 것은 테스트가 한다.
export function setUpCallDesk(options: DeskAppOptions = {}): TestApp {
  const app = setUpDeskApp(options);
  app.server.on('GET', DETAIL_101, () => json(200, serverResponses.callDetail));
  return app;
}

// 보낸 메시지나 받아 온 응답이 화면에 반영될 때까지 한 박자 기다린다.
export async function settle(): Promise<void> {
  await act(async () => {
    await new Promise<void>((resolve) => {
      setTimeout(resolve, 0);
    });
  });
}

export async function receive(
  app: TestApp,
  destination: string,
  ...messages: unknown[]
): Promise<void> {
  for (const message of messages) {
    app.stomp.send(destination, message);
  }
  await settle();
}

// 통화 화면 전체. 지난 상담의 한 건 한 건도 article 이라 class 로 가려 낸다.
export function callView(): HTMLElement {
  const view = document.querySelector<HTMLElement>('article.callview');
  if (view === null) {
    throw new Error('통화 화면이 그려지지 않았다');
  }
  return view;
}

// 요청 본문에서 한 칸을 꺼낸다. 본문이 그 모양이 아니면 undefined 다.
export function bodyField(body: unknown, field: string): unknown {
  return typeof body === 'object' && body !== null
    ? Object.entries(body).find(([key]) => key === field)?.[1]
    : undefined;
}
