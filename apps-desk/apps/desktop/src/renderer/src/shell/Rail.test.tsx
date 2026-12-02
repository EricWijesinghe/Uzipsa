import { serverMessages } from '@desk/api/testing';
import { act, render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { setUpDeskApp } from '../desk/test-desk';
import { LIVE_CALLS, MY_CALLS } from '../live/test-live-store';

import type { DeskAppOptions } from '../desk/test-desk';
import type { TestApp } from '../test-app';

async function renderDesk(options: DeskAppOptions = {}): Promise<TestApp> {
  const app = setUpDeskApp(options);
  render(app.element);
  await app.start();
  return app;
}

async function receive(app: TestApp, destination: string, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    app.stomp.send(destination, message);
  }
  await act(async () => {
    await new Promise<void>((resolve) => {
      setTimeout(resolve, 0);
    });
  });
}

function rail(): HTMLElement {
  return screen.getByRole('navigation', { name: '메뉴' });
}

describe('왼쪽 메뉴의 표시', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('수신 기록에 오늘의 부재중 수를 붙인다. 없으면 붙이지 않는다', async () => {
    await renderDesk();

    expect(within(rail()).getByRole('img', { name: '부재중 1통' })).toHaveTextContent('1');
  });

  it('부재중이 없으면 숫자를 붙이지 않는다', async () => {
    await renderDesk({ calls: [] });

    expect(within(rail()).queryByRole('img', { name: /부재중/ })).toBeNull();
  });

  it('다른 화면을 보는 중에 내 자리가 울리면 상담 메뉴에 표시가 뜬다. 상담 화면에서는 뜨지 않는다', async () => {
    const user = userEvent.setup();
    const app = await renderDesk({ path: '/history' });

    await receive(app, MY_CALLS, serverMessages.callRing);

    expect(within(rail()).getByRole('img', { name: '울리는 전화 있음' })).toBeInTheDocument();

    await user.click(within(rail()).getByRole('link', { name: /상담/ }));

    expect(within(rail()).queryByRole('img', { name: '울리는 전화 있음' })).toBeNull();
  });

  it('다른 자리에서 울리는 전화나 넘어간 전화에는 표시하지 않는다', async () => {
    const app = await renderDesk({ path: '/history' });

    await receive(app, LIVE_CALLS, serverMessages.liveUpsertUnlocated);
    await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callPassed);

    expect(within(rail()).queryByRole('img', { name: '울리는 전화 있음' })).toBeNull();
  });
});
