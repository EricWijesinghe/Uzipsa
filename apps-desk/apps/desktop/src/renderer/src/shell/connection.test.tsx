import { failure, json, serverResponses } from '@desk/api/testing';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop } from '../test-setup';

import type { TestApp } from '../test-app';

const REFRESH = '/v1/auth/refresh';

// 김상담이 로그인해 있고 서버와 붙어 있는 앱. 그 뒤의 시간은 테스트가 흘려보낸다.
async function renderApp(path = '/'): Promise<TestApp> {
  const app = createTestApp({ path });
  render(app.element);
  await app.start();
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
  });
  return app;
}

async function pass(ms: number): Promise<void> {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

function statusBar(): HTMLElement {
  return screen.getByRole('contentinfo');
}

// 상태 표시줄의 첫 항목이 서버와의 연결이다. 그 뒤에 키폰 연결이 온다.
function serverStatus(): HTMLElement {
  const [first] = within(statusBar()).getAllByRole('status');
  if (first === undefined) {
    throw new Error('상태 표시줄에 연결 상태가 없다');
  }
  return first;
}

function setting(title: string): HTMLElement {
  const row = screen.getByText(title).closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error(`설정에 "${title}" 줄이 없다`);
  }
  return row;
}

describe('서버와의 연결 상태', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('붙어 있으면 상태 표시줄에 "서버 연결됨"이 보이고, 알림 영역 아이콘에도 알린다', async () => {
    await renderApp();

    expect(serverStatus()).toHaveTextContent(/^서버 연결됨$/);
    expect(statusBar().querySelector('.dot')).toHaveClass('dot--ok');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('online');
  });

  it('끊기면 바로 "다시 연결하는 중"으로 알린다. 스스로 다시 붙으므로 단추는 없다', async () => {
    const app = await renderApp();
    app.stomp.mode('down');

    app.stomp.drop();
    await pass(0);

    expect(screen.getByRole('alert')).toHaveTextContent('다시 연결하는 중');
    expect(screen.queryByRole('button', { name: '다시 연결' })).not.toBeInTheDocument();
    expect(serverStatus()).toHaveTextContent('서버 다시 연결하는 중');
    expect(statusBar().querySelector('.dot')).toHaveClass('dot--warn');
    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('reconnecting');
  });

  it('다시 붙으면 알림이 사라진다', async () => {
    const app = await renderApp();

    app.stomp.drop();
    await pass(1000);

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(serverStatus()).toHaveTextContent('서버 연결됨');
    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('online');
  });

  it('30초 넘게 못 붙으면 "서버 연결 끊김"과 "다시 연결" 단추를 보이고, 누르면 기다리지 않고 붙어 본다', async () => {
    const app = await renderApp();
    app.stomp.mode('down');
    app.stomp.drop();

    await pass(30_000);

    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김울림이 오지 않아요');
    expect(serverStatus()).toHaveTextContent('서버 연결 끊김');
    expect(statusBar().querySelector('.dot')).toHaveClass('dot--miss');
    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('offline');

    app.stomp.mode('open');
    fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));
    await pass(0);

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(serverStatus()).toHaveTextContent('서버 연결됨');
  });

  it('끊겨 있어도 화면은 그대로 쓸 수 있다', async () => {
    const app = await renderApp('/history');
    app.stomp.mode('down');

    app.stomp.drop();
    await pass(30_000);

    expect(screen.getByRole('heading', { level: 1, name: '수신 기록' })).toBeInTheDocument();
  });

  it('설정 화면의 서버 줄도 같은 상태를 보인다', async () => {
    const app = await renderApp('/settings');

    expect(setting('서버')).toHaveTextContent('연결됨');

    app.stomp.mode('down');
    app.stomp.drop();
    await pass(0);

    expect(setting('서버')).toHaveTextContent('다시 연결하는 중');

    await pass(30_000);

    expect(setting('서버')).toHaveTextContent('연결 끊김');
  });

  it('처음 붙는 동안은 알리지 않는다 — 켤 때마다 알림이 번쩍이지 않는다. 설정에는 붙는 중이라고 적는다', async () => {
    const app = createTestApp({ path: '/settings' });
    // 서버가 답이 없어 붙는 데 오래 걸린다.
    app.stomp.mode('silent');
    render(app.element);
    await act(async () => {
      await app.auth.start();
    });

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(statusBar()).not.toHaveTextContent('서버');
    expect(setting('서버')).toHaveTextContent('연결하는 중');
    expect(desktop.setConnectionStatus).not.toHaveBeenCalled();
  });

  it('로그아웃하면 알림 영역 아이콘을 처음 상태로 돌린다', async () => {
    const app = await renderApp();

    await act(async () => {
      await app.auth.logout();
    });

    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('idle');
  });
});

describe('켤 때 서버에 닿지 못했을 때', () => {
  it('"서버 연결 끊김"으로 알리고, "다시 연결"을 누르면 로그인부터 다시 해서 붙는다', async () => {
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await app.start();

    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김');
    expect(serverStatus()).toHaveTextContent('서버 연결 끊김');
    expect(desktop.setConnectionStatus).toHaveBeenLastCalledWith('offline');

    app.server.on('POST', REFRESH, () => json(200, serverResponses.tokenRefresh));
    fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));

    expect(await within(statusBar()).findByText('서버 연결됨')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
