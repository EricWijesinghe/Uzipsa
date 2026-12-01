import { serverMessages, serverResponses } from '@desk/api/testing';
import { act, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE_CALLS, MY_CALLS } from '../live/test-live-store';
import { ANSWERED_HERE, PICKED_UP, TAKEN, TALKING_HERE, TALKING_THERE } from '../live/test-talking';

import { callView, receive } from './test-call-view';
import { setUpDeskApp, TWO_CALLS } from './test-desk';

import type { TestApp } from '../test-app';
import type { DeskAppOptions } from './test-desk';

const RING_101 = serverMessages.callRing;
// 견본의 실시간 목록(서버 시각 14:05:07): 101 은 자리 2(김상담 = 나)에서 14:05:06 에 당겨받아 통화 중이다.
const TALKING = serverResponses.liveTalking.data;
// 울리는 자리를 모르는 채 울리고 있는 103.
const [, RINGING_103] = serverResponses.live.data.live;

async function renderDesk(options: DeskAppOptions = {}): Promise<TestApp> {
  const app = setUpDeskApp({ calls: [], ...options });
  render(app.element);
  await app.start();
  return app;
}

// 시간을 테스트가 흘려보내는 앱. 화면의 초 시계가 가짜 시계로 돌도록 그리기 전에 시계부터 바꾼다.
async function renderDeskOnFakeClock(options: DeskAppOptions): Promise<TestApp> {
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
  });
  const app = setUpDeskApp({ calls: [], ...options });
  render(app.element);
  await act(async () => {
    await app.auth.start();
    await vi.advanceTimersByTimeAsync(0);
  });
  return app;
}

function pane(): HTMLElement {
  return screen.getByRole('region', { name: '오늘 들어온 전화' });
}

function groups(): (string | null)[] {
  return [...pane().querySelectorAll('.group-head')].map((head) => head.textContent);
}

function rows(): string[] {
  return [...pane().querySelectorAll('.call-row')].map((row) => row.textContent);
}

function status(): HTMLElement {
  const line = callView().querySelector<HTMLElement>('.cmdbar__status');
  if (line === null) {
    throw new Error('명령 줄이 그려지지 않았다');
  }
  return line;
}

describe('통화 중 · 당겨받음', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('오늘 칸', () => {
    it('통화 중인 전화는 울리는 중 아래에 따로 모은다. 받은 자리와 받은 사람을 적는다', async () => {
      await renderDesk({ snapshot: { ...TALKING, live: [RINGING_103, ...TALKING.live] } });

      expect(groups()).toStrictEqual(['울리는 중1', '통화 중1', '지난 전화']);
      expect(rows()[0]).toContain('발신번호 표시 제한');
      expect(rows()[1]).toContain('010-1234-5678가브랜드 · 자리 2 · 김상담');
      expect(pane().querySelector('.pane-head__meta')).toHaveTextContent('2통');
    });

    it('울리는 전화가 없으면 통화 중 묶음만 보인다', async () => {
      await renderDesk({ snapshot: TALKING });

      expect(groups()).toStrictEqual(['통화 중1', '지난 전화']);
    });

    it('통화 중인 줄의 시계는 받은 때부터 세고 1초마다 고친다', async () => {
      await renderDeskOnFakeClock({ snapshot: TALKING });

      // 서버 시각 14:05:07 에 맞췄다. 받은 때는 14:05:06 이다.
      expect(/\d\d:\d\d/.exec(rows()[0] ?? '')?.[0]).toBe('00:01');

      await act(async () => {
        await vi.advanceTimersByTimeAsync(5000);
      });

      expect(/\d\d:\d\d/.exec(rows()[0] ?? '')?.[0]).toBe('00:06');
    });

    it('내가 통화 중인 전화는 누를 수 있고 "내 자리"라고 적는다', async () => {
      await renderDesk({ snapshot: TALKING });

      expect(within(pane()).getByRole('button', { name: /010-1234-5678/ })).toHaveTextContent(
        '내 자리',
      );
    });

    it('다른 자리에서 통화 중인 전화는 줄만 보이고 누를 수 없다', async () => {
      await renderDesk({
        snapshot: { ...TALKING, live: [TALKING_THERE.payload], myCards: [] },
      });

      expect(rows()[0]).toContain('010-1234-5678가브랜드 · 자리 3 · 박상담');
      expect(rows()[0]).not.toContain('내 자리');
      expect(within(pane()).queryByRole('button', { name: /010-1234-5678/ })).toBeNull();
    });

    it('지난 전화의 받은 사람 옆에 당겨받음을 적는다', async () => {
      const [answered] = TWO_CALLS;
      await renderDesk({
        calls: [
          {
            ...answered,
            answeredByUserId: '00000000-0000-7000-8000-000000000003',
            answeredByName: '박상담',
            pickedUp: true,
          },
        ],
      });

      expect(rows()[0]).toMatch(/박상담 · 당겨받음$/);
    });
  });

  describe('통화 화면', () => {
    it('받는 순간 "통화 중"으로 바뀌고 받은 때부터 시계가 돈다', async () => {
      const app = await renderDesk();
      await receive(app, MY_CALLS, RING_101);
      expect(status()).toHaveTextContent('울리는 중');

      await receive(app, MY_CALLS, ANSWERED_HERE);
      await receive(app, LIVE_CALLS, TALKING_HERE);

      expect(callView()).toHaveAttribute('data-status', 'TALKING');
      expect(status()).toHaveTextContent(/^통화 중\d\d:\d\d$/);
    });

    it('내가 당겨받으면 울린 적 없는 그 전화가 탭으로 열리고 "통화 중 · 당겨받음"이다', async () => {
      const app = await renderDesk();
      expect(document.querySelector('article.callview')).toBeNull();

      await receive(app, MY_CALLS, PICKED_UP);

      expect(screen.getByRole('tab', { name: /광주/ })).toHaveAttribute('aria-selected', 'true');
      expect(status()).toHaveTextContent(/^통화 중\d\d:\d\d당겨받음$/);
      expect(within(callView()).getByText('010-1234-5678')).toBeInTheDocument();
    });

    it('내 자리에서 울리던 전화를 다른 자리가 당겨받으면 누가 받았는지를 보인다', async () => {
      const app = await renderDesk();
      await receive(app, MY_CALLS, RING_101);

      await receive(app, MY_CALLS, TAKEN);
      await receive(app, LIVE_CALLS, TALKING_THERE);

      expect(callView()).toHaveAttribute('data-status', 'PASSED');
      expect(status()).toHaveTextContent('다른 자리에서 당겨받음자리 3 · 박상담');
      // 오늘 칸의 그 줄은 여전히 열 수 있지만 더는 내 자리의 전화가 아니다.
      const row = within(pane()).getByRole('button', { name: /010-1234-5678/ });
      expect(row).toHaveTextContent('자리 3 · 박상담');
      expect(row).not.toHaveTextContent('내 자리');
    });

    it('당겨받은 통화가 끝나면 "받음"과 받은 사람 옆에 당겨받음이 남는다', async () => {
      const app = await renderDesk();
      await receive(app, MY_CALLS, PICKED_UP);

      await receive(app, MY_CALLS, {
        ...serverMessages.callEnded,
        payload: { ...serverMessages.callEnded.payload, pickedUp: true },
      });

      expect(callView()).toHaveAttribute('data-status', 'ANSWERED');
      expect(status()).toHaveTextContent('받음김상담 · 당겨받음');
    });
  });
});
