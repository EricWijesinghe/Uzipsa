import { json, serverMessages, serverResponses, success } from '@desk/api/testing';
import { formatTime } from '@desk/ui';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE_CALLS } from '../live/test-live-store';
import { currentUrl, resizeWindow } from '../test-app';

import { CALLS, pageOf, setUpDeskApp, TWO_CALLS } from './test-desk';

import type { TestApp } from '../test-app';
import type { DeskAppOptions } from './test-desk';

// 견본의 두 통이 들어온 시각(서버 시각 14:05). 화면에는 PC 의 시간대로 보인다.
const AT = formatTime(new Date('2026-11-10T14:05:00+09:00'));

async function renderDesk(options: DeskAppOptions = {}): Promise<TestApp> {
  const app = setUpDeskApp(options);
  render(app.element);
  await app.start();
  return app;
}

// 시간을 테스트가 흘려보내는 앱. 화면의 초 시계가 가짜 시계로 돌도록 그리기 전에 시계부터 바꾼다.
async function renderDeskOnFakeClock(options: DeskAppOptions = {}): Promise<TestApp> {
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
  });
  const app = setUpDeskApp(options);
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

function rows(): string[] {
  return [...pane().querySelectorAll('.call-row')].map((row) => row.textContent);
}

async function pass(ms: number): Promise<void> {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

describe('오늘 들어온 전화', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('오늘 몇 통인지와, 통화마다 번호 · 지역 · 브랜드 · 유입 경로 · 시각 · 받은 사람을 보인다', async () => {
    await renderDesk();

    expect(within(pane()).getByRole('heading', { name: '오늘' })).toBeInTheDocument();
    expect(pane().querySelector('.pane-head__meta')).toHaveTextContent('2통');
    expect(rows()).toStrictEqual([
      `010-1234-5678광주 · 가브랜드 · 네이버${AT}나`,
      `발신번호 표시 제한050 정보 없음${AT}부재중`,
    ]);
  });

  it('내가 받은 전화에는 "나", 남이 받은 전화에는 그 사람 이름, 결과를 모르면 "미확인"이라고 적는다', async () => {
    const [answered] = TWO_CALLS;
    await renderDesk({
      calls: [
        {
          ...answered,
          callId: 201,
          answeredByUserId: '00000000-0000-7000-8000-000000000003',
          answeredByName: '박상담',
        },
        {
          ...answered,
          callId: 202,
          status: 'UNKNOWN',
          answeredByUserId: null,
          answeredByName: null,
        },
      ],
    });

    expect(rows().map((row) => row.slice(-3))).toStrictEqual(['박상담', '미확인']);
  });

  it('부재중 줄은 번호를 빨갛게 보이도록 표시한다', async () => {
    await renderDesk();

    const missed = within(pane()).getByRole('button', { name: /번호 표시 제한/ });

    expect(missed).toHaveAttribute('data-tone', 'miss');
    expect(within(pane()).getByRole('button', { name: /010-1234-5678/ })).not.toHaveAttribute(
      'data-tone',
    );
  });

  it('내가 받은 전화 · 부재중으로 거른다. 부재중은 몇 통인지 단추에 적는다', async () => {
    const user = userEvent.setup();
    await renderDesk();

    await user.click(screen.getByRole('radio', { name: '내가 받은 전화' }));

    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('010-1234-5678');

    await user.click(screen.getByRole('radio', { name: '부재중 1' }));

    expect(rows()).toHaveLength(1);
    expect(rows()[0]).toContain('번호 표시 제한');

    await user.click(screen.getByRole('radio', { name: '전체' }));

    expect(rows()).toHaveLength(2);
  });

  it('보일 전화가 없으면 무엇이 없는지 짧게 적는다', async () => {
    const user = userEvent.setup();
    await renderDesk({ calls: [] });

    expect(pane().querySelector('.pane-head__meta')).toHaveTextContent('0통');
    expect(pane()).toHaveTextContent('전화 없음');

    await user.click(screen.getByRole('radio', { name: '내가 받은 전화' }));

    expect(pane()).toHaveTextContent('받은 전화 없음');

    await user.click(screen.getByRole('radio', { name: '부재중 0' }));

    expect(pane()).toHaveTextContent('부재중 없음');
  });

  describe('울리는 중', () => {
    // 견본: 101 은 자리 2(김상담 = 나)에서 울리고, 103 은 울리는 자리를 모른다.
    async function ringing(): Promise<TestApp> {
      return renderDeskOnFakeClock({ calls: [], snapshot: serverResponses.live.data });
    }

    it('지금 울리는 전화를 맨 위에 따로 모아 보인다. 모든 상담사의 것이 보인다', async () => {
      await ringing();

      expect(pane().querySelector('.pane-head__meta')).toHaveTextContent('2통');
      expect(pane().querySelector('.group-head')).toHaveTextContent('울리는 중2');
      expect(rows()).toHaveLength(2);
      expect(rows()[0]).toContain('010-1234-5678가브랜드 · 자리 2 · 김상담');
      expect(rows()[1]).toContain('발신번호 표시 제한브랜드 미확인 · 울리는 자리 없음');
    });

    it('받은 지 얼마나 됐는지를 서버 시각으로 세어 1초마다 고친다', async () => {
      await ringing();

      // 서버 시각 14:05:07 에 맞췄다. 101 은 그때, 103 은 14:05:00 에 받았다.
      expect(rows().map((row) => /\d\d:\d\d/.exec(row)?.[0])).toStrictEqual(['00:00', '00:07']);

      await pass(5000);

      expect(rows().map((row) => /\d\d:\d\d/.exec(row)?.[0])).toStrictEqual(['00:05', '00:12']);
    });

    it('내 자리에서 울린 전화만 누를 수 있고 "내 자리"라고 적는다', async () => {
      await ringing();

      expect(within(pane()).getByRole('button', { name: /010-1234-5678/ })).toHaveTextContent(
        '내 자리',
      );
      expect(within(pane()).queryByRole('button', { name: /번호 표시 제한/ })).toBeNull();
    });

    it('거르는 중에는 울리는 전화 묶음을 보이지 않는다', async () => {
      const app = await renderDesk({ calls: [], snapshot: serverResponses.live.data });
      const user = userEvent.setup();
      expect(app.live.getState().calls).toHaveLength(2);

      await user.click(screen.getByRole('radio', { name: '부재중 0' }));

      expect(pane().querySelector('.group-head')).toBeNull();
      expect(rows()).toHaveLength(0);
    });

    it('통화가 끝나면 울리는 중에서 빠지고, 다시 받은 목록의 지난 전화로 내려온다', async () => {
      const app = await ringing();
      const [, missed] = TWO_CALLS;
      app.server.on('GET', CALLS, () => success(pageOf([missed])));

      // 견본의 종료 메시지는 3분 뒤 것이다. 101 이 아직 울리고 있을 시각으로 당겨 보낸다.
      app.stomp.send(LIVE_CALLS, {
        ...serverMessages.liveRemove,
        serverTime: '2026-11-10T14:05:10',
        payload: { callId: 103 },
      });
      await pass(300);

      expect(
        [...pane().querySelectorAll('.group-head')].map((head) => head.textContent),
      ).toStrictEqual(['울리는 중1', '지난 전화']);
      expect(rows()[1]).toContain('부재중');
    });
  });

  describe('오른쪽 클릭', () => {
    function menuItems(): (string | null)[] {
      return screen.getAllByRole('menuitem').map((item) => item.textContent);
    }

    it('줄에서 탭으로 열기 · 번호 복사 · 이 번호 기록 검색을 고른다', async () => {
      const user = userEvent.setup();
      const app = await renderDesk();
      app.server.on('GET', '/v1/desk/calls/101', () => json(200, serverResponses.callDetail));
      const row = within(pane()).getByRole('button', { name: /010-1234-5678/ });

      fireEvent.contextMenu(row);
      await screen.findByRole('menu');

      expect(menuItems()).toStrictEqual(['탭으로 열기', '번호 복사', '이 번호 기록 검색']);

      await user.click(screen.getByRole('menuitem', { name: '탭으로 열기' }));

      expect(await screen.findByRole('tab')).toHaveTextContent('광주5678');

      fireEvent.contextMenu(row);
      await user.click(await screen.findByRole('menuitem', { name: '번호 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');

      fireEvent.contextMenu(row);
      await user.click(await screen.findByRole('menuitem', { name: '이 번호 기록 검색' }));

      expect(currentUrl(app.router)).toBe('/search?callerNumber=01012345678');
    });

    it('번호를 숨긴 전화에는 탭으로 열기만 있다', async () => {
      await renderDesk();

      fireEvent.contextMenu(within(pane()).getByRole('button', { name: /번호 표시 제한/ }));
      await screen.findByRole('menu');

      expect(menuItems()).toStrictEqual(['탭으로 열기']);
    });

    it('다른 자리에서 울리는 전화는 탭으로 열 수 없다. 번호 복사와 검색만 있다', async () => {
      const app = await renderDesk();
      await act(async () => {
        app.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
        await Promise.resolve();
      });
      const ringing = await within(pane()).findByText('010-1234-5678', {
        selector: '.call-row--live .row__title',
      });

      fireEvent.contextMenu(ringing);
      await screen.findByRole('menu');

      expect(menuItems()).toStrictEqual(['번호 복사', '이 번호 기록 검색']);
    });
  });

  describe('창이 좁아 접혔을 때', () => {
    it('떠 있는 목록에 닫는 단추가 생긴다', async () => {
      const user = userEvent.setup();
      await renderDesk();

      expect(within(pane()).queryByRole('button', { name: '목록 닫기' })).toBeNull();

      resizeWindow(1100);
      await user.click(screen.getByRole('button', { name: /오늘/ }));
      await user.click(within(pane()).getByRole('button', { name: '목록 닫기' }));

      expect(screen.getByRole('button', { name: /오늘/ })).toHaveAttribute('aria-pressed', 'false');
    });

    it('여는 단추에 오늘의 부재중 수를 붙인다', async () => {
      await renderDesk();
      resizeWindow(1100);

      const open = screen.getByRole('button', { name: /오늘/ });

      expect(open).toHaveTextContent('오늘1');
      expect(within(open).getByRole('img', { name: '부재중 1통' })).toBeInTheDocument();
    });
  });
});
