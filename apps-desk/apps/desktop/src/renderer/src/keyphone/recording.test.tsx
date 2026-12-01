import { json, serverMessages, serverResponses } from '@desk/api/testing';
import { render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE_CALLS, MY_CALLS } from '../live/test-live-store';
import { ANSWERED_HERE, TALKING_HERE } from '../live/test-talking';
import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { RECORD_TIMEOUT_MS } from './keyphone-calls';
import { ANSWERED, ENDED, turns } from './test-keyphone';

import type { KeyphoneCommand } from '../../../shared/keyphone';
import type { TestApp } from '../test-app';

const ANSWER = { type: 'answered', callerNumber: '01012345678' } as const;

async function pass(ms = 0): Promise<void> {
  await act(async () => {
    await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
  });
}

// 김상담이 로그인해 키폰에 붙어 있는 앱. 서버는 받음 · 끝 알림을 받아 준다.
async function renderApp(): Promise<TestApp> {
  const app = createTestApp();
  app.server.on('POST', ANSWERED, () => json(200, serverResponses.phoneSignal));
  app.server.on('POST', ENDED, () => json(200, serverResponses.phoneSignal));
  render(app.element);
  await act(async () => {
    await app.auth.start();
  });
  await pass();
  return app;
}

// 녹음하라는 명령에 보조 프로그램이 어떻게 답하는지 정한다. 로그인은 늘 된다.
function recordAnswers(reply: 'ok' | 'fail' | 'silent'): void {
  desktop.sendKeyphone.mockImplementation((command) => {
    if (command.type === 'login') {
      tellKeyphone({ type: 'login', ok: true, exten: '3882' });
    } else if (reply !== 'silent') {
      tellKeyphone({ type: 'record', ok: reply === 'ok' });
    }
  });
}

function commands(): KeyphoneCommand['type'][] {
  return desktop.sendKeyphone.mock.calls.map(([command]) => command.type);
}

function recording(app: TestApp): string {
  return app.keyphone.getState().recording;
}

// 내 자리에서 울리던 101 을 키폰으로 받는다. 서버가 그 알림을 받아 화면에 "통화 중"을 보낸 것까지 흉내 낸다.
async function answer(app: TestApp): Promise<void> {
  act(() => {
    app.stomp.send(MY_CALLS, serverMessages.callRing);
  });
  await pass();
  act(() => {
    tellKeyphone(ANSWER);
    app.stomp.send(MY_CALLS, ANSWERED_HERE);
    app.stomp.send(LIVE_CALLS, TALKING_HERE);
  });
  await pass();
}

function statusLine(): HTMLElement {
  const line = document.querySelector<HTMLElement>('article.callview .cmdbar__status');
  if (line === null) {
    throw new Error('통화 화면의 머리 줄이 없다');
  }
  return line;
}

describe('통화 녹음', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('시작', () => {
    it('내 키폰이 전화를 받는 순간 녹음을 시작하라고 시킨다', async () => {
      const app = await renderApp();
      expect(commands()).toStrictEqual(['login']);

      act(() => {
        tellKeyphone(ANSWER);
      });
      await pass();

      expect(commands()).toStrictEqual(['login', 'startRecord']);
      expect(recording(app)).toBe('on');
    });

    it('시작됐다는 답을 듣기 전에는 "시작하는 중"이다. 5초 넘게 답이 없으면 못 한 것으로 본다', async () => {
      recordAnswers('silent');
      const app = await renderApp();

      act(() => {
        tellKeyphone(ANSWER);
      });
      await pass(RECORD_TIMEOUT_MS - 1);
      expect(recording(app)).toBe('starting');

      await pass(1);

      expect(recording(app)).toBe('failed');
    });

    it('못 했다는 답이 오면 못 한 것이다. 늦게라도 됐다는 답이 오면 녹음 중으로 고친다', async () => {
      recordAnswers('fail');
      const app = await renderApp();

      act(() => {
        tellKeyphone(ANSWER);
      });
      await pass();
      expect(recording(app)).toBe('failed');

      act(() => {
        tellKeyphone({ type: 'record', ok: true });
      });

      expect(recording(app)).toBe('on');
    });

    it('통화가 끝나면 녹음 상태를 비운다. 통화 중이 아닐 때 온 녹음 결과는 버린다', async () => {
      const app = await renderApp();
      act(() => {
        tellKeyphone(ANSWER);
      });
      await pass();

      act(() => {
        tellKeyphone({ type: 'ended', answered: true });
        tellKeyphone({ type: 'record', ok: true });
      });
      await pass();

      expect(recording(app)).toBe('idle');
    });

    it('시작됐는지 듣지 못한 채 키폰과 끊기면 못 한 것으로 본다. 이미 시작된 녹음은 그대로 둔다', async () => {
      recordAnswers('silent');
      const app = await renderApp();
      act(() => {
        tellKeyphone(ANSWER);
        tellKeyphone({ type: 'disconnected' });
      });
      await pass();
      expect(recording(app)).toBe('failed');

      await pass(2000);
      recordAnswers('ok');
      act(() => {
        tellKeyphone(ANSWER);
        tellKeyphone({ type: 'disconnected' });
      });
      await pass();

      expect(recording(app)).toBe('on');
    });

    it('키폰에 붙기 전에 온 받음에는 녹음을 시키지 않는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => undefined);
      const app = await renderApp();

      act(() => {
        tellKeyphone(ANSWER);
      });
      await pass();

      expect(commands()).toStrictEqual(['login']);
      expect(recording(app)).toBe('idle');
    });
  });

  describe('통화 화면의 표시', () => {
    it('녹음이 되고 있으면 "통화 중" 옆에 "녹음 중"을 보인다', async () => {
      const app = await renderApp();

      await answer(app);

      expect(statusLine()).toHaveTextContent(/^통화 중\d\d:\d\d녹음 중$/);
      expect(within(statusLine()).getByRole('status')).toHaveTextContent('녹음 중');
    });

    it('녹음을 시작하지 못했으면 "녹음 안 됨"으로 알린다', async () => {
      recordAnswers('fail');
      const app = await renderApp();

      await answer(app);

      expect(within(statusLine()).getByRole('alert')).toHaveTextContent('녹음 안 됨');
      expect(statusLine().querySelector('.rec')).toHaveClass('rec--off');
    });

    it('시작됐는지 아직 듣지 못한 동안에는 아무것도 적지 않는다', async () => {
      recordAnswers('silent');
      const app = await renderApp();

      await answer(app);

      expect(statusLine()).toHaveTextContent(/^통화 중\d\d:\d\d$/);
    });

    it('통화가 끝나면 표시가 사라진다', async () => {
      const app = await renderApp();
      await answer(app);

      act(() => {
        tellKeyphone({ type: 'ended', answered: true });
        app.stomp.send(MY_CALLS, serverMessages.callEnded);
      });
      await pass();

      expect(screen.queryByText('녹음 중')).not.toBeInTheDocument();
      expect(statusLine()).toHaveTextContent('받음김상담');
    });

    it('통화가 끝난 뒤 녹음 파일이 이 PC 의 녹취 폴더에 들어오면, 그 통화 화면에 녹취가 나타난다', async () => {
      const file = '3882-01012345678_20261110140506_mix.wav';
      Object.defineProperty(URL, 'createObjectURL', {
        value: () => 'blob:rec',
        configurable: true,
      });
      Object.defineProperty(URL, 'revokeObjectURL', { value: () => undefined, configurable: true });
      desktop.locateRecording.mockResolvedValue(file);
      desktop.hasRecording.mockResolvedValue(true);
      desktop.readRecording.mockResolvedValue(new Uint8Array([82, 73, 70, 70]));
      const app = await renderApp();
      app.server.on('POST', '/v1/desk/calls/101/recordings', () => json(200, serverResponses.ok));
      await answer(app);

      act(() => {
        tellKeyphone({ type: 'ended', answered: true });
        app.stomp.send(MY_CALLS, serverMessages.callEnded);
      });
      await pass();
      expect(screen.queryByRole('heading', { level: 3, name: '녹취' })).not.toBeInTheDocument();

      await pass(5000);

      expect(screen.getByRole('heading', { level: 3, name: '녹취' })).toBeInTheDocument();
      expect(screen.getByRole('button', { name: '재생' })).toBeInTheDocument();
      expect(desktop.readRecording).toHaveBeenCalledWith(file);
    });
  });
});
