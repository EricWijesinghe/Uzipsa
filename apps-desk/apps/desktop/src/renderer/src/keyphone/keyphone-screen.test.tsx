import { json, serverResponses } from '@desk/api/testing';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { GIVE_UP_MS } from './keyphone-store';
import { turns } from './test-keyphone';

import type { TestApp } from '../test-app';

async function pass(ms = 0): Promise<void> {
  await act(async () => {
    await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
  });
}

// 김상담이 로그인해 있는 앱. 시간은 테스트가 흘려보낸다.
async function renderApp(path = '/', prepare?: (app: TestApp) => void): Promise<TestApp> {
  const app = createTestApp({ path });
  prepare?.(app);
  render(app.element);
  await act(async () => {
    await app.auth.start();
  });
  await pass();
  return app;
}

function withoutPhone(app: TestApp): void {
  app.server.on('GET', '/v1/desk/me', () =>
    json(200, { success: true, data: { ...serverResponses.me.data, phones: [] } }),
  );
}

// 보조 프로그램이 뜨기는 하는데 키폰에 붙지 못한다.
function failLogins(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: false, reason: 'failed' });
  });
}

// 붙어 있다가 끊기고, 2초 뒤 스스로 다시 붙는다.
async function dropAndReconnect(): Promise<void> {
  tellKeyphone({ type: 'disconnected' });
  await pass(2000);
}

function statusBar(): HTMLElement {
  return screen.getByRole('contentinfo');
}

// 상태 표시줄의 키폰 항목. 서버 항목 다음에 온다.
function keyphoneStatus(): HTMLElement {
  const [, second] = within(statusBar()).getAllByRole('status');
  if (second === undefined) {
    throw new Error('상태 표시줄에 키폰 연결이 없다');
  }
  return second;
}

function seat(): HTMLElement {
  const chip = document.querySelector<HTMLElement>('.titlebar__seat');
  if (chip === null) {
    throw new Error('제목 줄에 자리 표시가 없다');
  }
  return chip;
}

function setting(title: string): HTMLElement {
  const row = screen.getByText(title).closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error(`설정에 "${title}" 줄이 없다`);
  }
  return row;
}

describe('키폰 연결 상태를 보이는 곳', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('상태 표시줄 · 제목 줄 · 정보 막대', () => {
    it('붙어 있으면 상태 표시줄에 서버 다음으로 "키폰 연결됨"이 보인다. 알림은 없다', async () => {
      await renderApp();

      expect(statusBar()).toHaveTextContent(/^서버 연결됨키폰 연결됨자리 2/);
      expect(keyphoneStatus().querySelector('.dot')).toHaveClass('dot--ok');
      expect(keyphoneStatus()).not.toHaveAttribute('data-tone');
      expect(seat()).toHaveAttribute('data-link', 'on');
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('끊기면 바로 "키폰 연결하는 중"이다. 스스로 다시 붙으므로 아직 알리지 않는다', async () => {
      await renderApp();
      failLogins();

      tellKeyphone({ type: 'disconnected' });
      await pass();

      expect(keyphoneStatus()).toHaveTextContent('키폰 연결하는 중');
      expect(keyphoneStatus().querySelector('.dot')).toHaveClass('dot--warn');
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('30초 넘게 못 붙으면 빨간 막대로 알리고, "다시 연결"을 누르면 바로 붙어 본다', async () => {
      await renderApp();
      failLogins();
      tellKeyphone({ type: 'disconnected' });

      await pass(GIVE_UP_MS);

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 끊김통화 중 표시와 녹음이 안 돼요',
      );
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결 끊김');
      expect(keyphoneStatus()).toHaveAttribute('data-tone', 'miss');
      expect(seat()).toHaveAttribute('data-link', 'off');

      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: true, exten: '3882' });
      });
      fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));
      await pass();

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결됨');
    });

    it('이 PC 에 키폰 연결 부품이 없으면 그렇다고 알린다. 등록한 뒤 "다시 연결"을 누르면 붙는다', async () => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'ready', available: false, reason: 'notInstalled' });
      });
      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨이 PC에 키폰 연결 부품이 없어요',
      );
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결 안 됨');
      expect(keyphoneStatus()).toHaveAttribute('data-tone', 'miss');
      expect(seat()).toHaveAttribute('data-link', 'missing');
      expect(seat()).toHaveAttribute('data-tone', 'miss');

      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'ready', available: true });
      });
      fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));
      await pass();

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결됨');
      expect(seat()).not.toHaveAttribute('data-tone');
    });

    it('부품이 있는데 시작하지 못한 것은 없는 것과 갈라 알린다', async () => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'ready', available: false, reason: 'failed' });
      });
      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨키폰 연결 부품을 시작하지 못했어요',
      );
      expect(screen.getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
      expect(seat()).toHaveAttribute('data-link', 'broken');
    });

    it('센트릭스가 비밀번호를 받아 주지 않으면 관리자에게 알리라고 한다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'wrongPassword' });
      });
      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨키폰 비밀번호가 달라요. 관리자에게 알려 주세요',
      );
      expect(screen.getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
      expect(seat()).toHaveAttribute('data-link', 'rejected');
    });

    it('센트릭스에 없는 번호면 비밀번호가 다른 것과 갈라 알린다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'notFound' });
      });
      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨없는 키폰 번호예요. 관리자에게 알려 주세요',
      );
      expect(seat()).toHaveAttribute('data-link', 'unknown');
    });

    it('다른 프로그램이 내 키폰을 쓰고 있으면 없는 번호가 아니라 그렇다고 알린다. 그 프로그램을 끄면 스스로 붙는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'inUse' });
      });
      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨이 키폰을 다른 프로그램이 쓰고 있어요. IQ200을 끄면 스스로 연결돼요',
      );
      expect(screen.getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결 안 됨');
      expect(seat()).toHaveAttribute('data-link', 'occupied');

      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: true, exten: '3321' });
      });
      await pass(60_000);

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결됨');
    });

    it('붙자마자 끊기기를 되풀이하면 다른 프로그램을 꺼 보라고 알린다. "다시 연결"을 누르면 다시 붙는다', async () => {
      await renderApp();
      await dropAndReconnect();
      await dropAndReconnect();

      tellKeyphone({ type: 'disconnected' });
      await pass();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '키폰 연결 안 됨키폰 연결이 자꾸 끊겨요. IQ200이 켜져 있으면 꺼 주세요',
      );
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결 안 됨');
      expect(keyphoneStatus()).toHaveAttribute('data-tone', 'miss');
      expect(seat()).toHaveAttribute('data-link', 'unstable');

      fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));
      await pass();

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결됨');
    });

    it('서버와도 끊겨 있으면 서버 쪽만 알린다', async () => {
      const app = await renderApp();
      failLogins();
      tellKeyphone({ type: 'disconnected' });
      app.stomp.mode('down');
      app.stomp.drop();

      await pass(GIVE_UP_MS);

      expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김');
      expect(keyphoneStatus()).toHaveTextContent('키폰 연결 끊김');
    });

    it('배정된 키폰이 없는 사람에게는 키폰 연결을 보이지 않는다', async () => {
      await renderApp('/', withoutPhone);

      expect(within(statusBar()).getAllByRole('status')).toHaveLength(1);
      expect(statusBar()).not.toHaveTextContent('키폰');
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });
  });

  describe('설정', () => {
    it('"키폰 연결" 줄이 내 자리 아래에 있고, 붙어 있으면 "연결됨"이다', async () => {
      await renderApp('/settings');

      expect(setting('키폰 연결')).toHaveTextContent('키폰 연결연결됨');
      expect(setting('내 자리').nextElementSibling).toBe(setting('키폰 연결'));
      expect(within(setting('키폰 연결')).queryByRole('button')).not.toBeInTheDocument();
    });

    it('붙는 중이면 "연결하는 중"이다', async () => {
      desktop.startKeyphone.mockImplementation(() => undefined);
      await renderApp('/settings');

      expect(setting('키폰 연결')).toHaveTextContent('키폰 연결연결하는 중');
    });

    it('끊겼으면 까닭을 적고 "다시 연결" 단추를 둔다. 누르면 다시 붙는다', async () => {
      await renderApp('/settings');
      failLogins();
      tellKeyphone({ type: 'disconnected' });
      await pass(GIVE_UP_MS);

      const row = setting('키폰 연결');
      expect(row).toHaveTextContent('끊김 · 통화 중 표시와 녹음이 안 돼요');
      expect(row.querySelector('.setting__desc')).toHaveClass('setting__desc--miss');

      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: true, exten: '3882' });
      });
      fireEvent.click(within(row).getByRole('button', { name: '다시 연결' }));
      await pass();

      expect(setting('키폰 연결')).toHaveTextContent('키폰 연결연결됨');
    });

    it('보조 프로그램이 없는 PC 에서는 다시 설치하라고 적는다. 여기에도 "다시 연결" 단추가 있다', async () => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'missing' });
      });
      await renderApp('/settings');

      const row = setting('키폰 연결');
      expect(row).toHaveTextContent(
        '연결 안 됨 · 키폰 연결 프로그램이 없어요. 프로그램을 다시 설치해 주세요',
      );
      expect(within(row).getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
    });

    it('Windows 가 보조 프로그램을 띄워 주지 않으면 Windows 보안이나 백신을 보라고 적는다', async () => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'blocked' });
      });
      await renderApp('/settings');

      const row = setting('키폰 연결');
      expect(row).toHaveTextContent(
        '연결 안 됨 · 키폰 연결 프로그램을 실행하지 못했어요. Windows 보안이나 백신이 막았는지 확인해 주세요',
      );
      expect(within(row).getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
    });

    it('다른 프로그램이 내 키폰을 쓰고 있으면 그렇다고 적는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'inUse' });
      });
      await renderApp('/settings');

      const row = setting('키폰 연결');
      expect(row).toHaveTextContent(
        '연결 안 됨 · 이 키폰을 다른 프로그램이 쓰고 있어요. IQ200을 끄면 스스로 연결돼요',
      );
      expect(within(row).getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
    });

    it('붙자마자 끊기기를 되풀이해 멈췄으면 그렇다고 적는다', async () => {
      await renderApp('/settings');
      await dropAndReconnect();
      await dropAndReconnect();
      tellKeyphone({ type: 'disconnected' });
      await pass();

      const row = setting('키폰 연결');
      expect(row).toHaveTextContent(
        '연결 안 됨 · 키폰 연결이 자꾸 끊겨요. IQ200이 켜져 있으면 꺼 주세요',
      );
      expect(within(row).getByRole('button', { name: '다시 연결' })).toBeInTheDocument();
    });

    it('배정된 키폰이 없으면 이 줄이 없다', async () => {
      await renderApp('/settings', withoutPhone);

      expect(screen.queryByText('키폰 연결')).not.toBeInTheDocument();
    });
  });
});
