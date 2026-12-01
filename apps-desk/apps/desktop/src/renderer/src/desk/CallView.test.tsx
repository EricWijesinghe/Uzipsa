import { json, serverMessages, serverResponses } from '@desk/api/testing';
import { act, render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE_CALLS, MY_CALLS } from '../live/test-live-store';
import { currentUrl } from '../test-app';

import { setUpDeskApp } from './test-desk';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

const DETAIL = '/v1/desk/calls/101';

function setUp(): TestApp {
  const app = setUpDeskApp();
  app.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
  return app;
}

async function renderDesk(): Promise<{ readonly app: TestApp; readonly user: UserEvent }> {
  const app = setUp();
  render(app.element);
  await app.start();
  return { app, user: userEvent.setup() };
}

// 보낸 메시지나 받아 온 응답이 화면에 반영될 때까지 한 박자 기다린다.
async function settle(): Promise<void> {
  await act(async () => {
    await new Promise<void>((resolve) => {
      setTimeout(resolve, 0);
    });
  });
}

async function receive(app: TestApp, destination: string, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    app.stomp.send(destination, message);
  }
  await settle();
}

// 통화 화면 전체. 지난 상담의 한 건 한 건도 article 이라 이름으로 가려 낸다.
function call(): HTMLElement {
  return screen.getByRole('article', { name: /통화$/ });
}

function status(): HTMLElement {
  const line = call().querySelector<HTMLElement>('.cmdbar__status');
  if (line === null) {
    throw new Error('명령 줄이 그려지지 않았다');
  }
  return line;
}

describe('통화 화면', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('울리는 통화', () => {
    it('브랜드 · 지역 · 구를 제목으로, 유입 경로 · 050 · 번호 · 몇 번째 문의인지를 그 아래에 보인다', async () => {
      const { app } = await renderDesk();

      await receive(app, MY_CALLS, serverMessages.callRing);

      expect(call()).toHaveAccessibleName('010-1234-5678 통화');
      expect(call().querySelector('.ident__hero')).toHaveTextContent('가브랜드광주북구');
      expect(call().querySelector('.ident__sub')).toHaveTextContent('네이버0507-1234-5678');
      expect(call().querySelector('.ident__caller')).toHaveTextContent('010-1234-56782번째 문의');
    });

    it('받자마자 읽을 인사말과, 오늘 같은 지역 · 유입 경로로 몇 번째 전화인지를 보인다', async () => {
      const { app } = await renderDesk();

      await receive(app, MY_CALLS, serverMessages.callRing);

      expect(call().querySelector('.greeting__text')).toHaveTextContent(
        '안녕하세요, 가브랜드 광주 상담팀입니다.',
      );
      expect(call().querySelector('.today-line')).toHaveTextContent('오늘 광주 4번째네이버 2번째');
    });

    it('울리는 중임과 내 자리, 울린 지 몇 초인지를 보인다. 초는 1초마다 넘어간다', async () => {
      // 화면의 초 시계가 가짜 시계로 돌도록 그리기 전에 시계부터 바꾼다.
      vi.useFakeTimers({
        toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
      });
      const app = setUp();
      render(app.element);
      const pass = async (ms: number): Promise<void> => {
        await act(async () => {
          await vi.advanceTimersByTimeAsync(ms);
        });
      };
      await act(async () => {
        await app.auth.start();
      });
      await pass(0);

      // 서버 시각 14:05:00 에 받은 전화가 14:05:04 에 내 자리에서 울린다.
      app.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      app.stomp.send(MY_CALLS, serverMessages.callRing);
      await pass(0);

      expect(call()).toHaveAttribute('data-status', 'RINGING');
      expect(status()).toHaveTextContent('울리는 중00:04자리 2');

      await pass(3000);

      expect(status()).toHaveTextContent('울리는 중00:07자리 2');
    });

    it('처음 온 번호면 "첫 문의"라고 적는다', async () => {
      const { app } = await renderDesk();
      const { payload } = serverMessages.callRing;

      await receive(app, MY_CALLS, {
        ...serverMessages.callRing,
        payload: { ...payload, history: { previousCallCount: 0, recent: [] } },
      });

      expect(call().querySelector('.ident__caller')).toHaveTextContent('010-1234-5678첫 문의');
    });

    it('번호를 숨겼고 브랜드 · 지역을 모르는 전화는 모른다고 적고, 인사말과 번호 복사는 없다', async () => {
      const { app } = await renderDesk();

      await receive(app, MY_CALLS, serverMessages.callRingBare);

      expect(call()).toHaveAccessibleName('발신번호 표시 제한 통화');
      expect(call().querySelector('.ident__hero')).toHaveTextContent('브랜드 정하기지역 모름');
      expect(call().querySelector('.ident__caller')).toHaveTextContent('발신번호 표시 제한');
      expect(call().querySelector('.greeting')).toBeNull();
      expect(call().querySelector('.today-line')).toBeNull();
      expect(within(call()).queryByRole('button', { name: /번호 복사/ })).toBeNull();
      expect(within(call()).queryByRole('link', { name: /기록 검색/ })).toBeNull();
    });

    it('지역은 아는데 유입 경로를 모르면 "유입 경로 없음"이라고 적는다', async () => {
      const { app } = await renderDesk();
      const { payload } = serverMessages.callRing;

      await receive(app, MY_CALLS, {
        ...serverMessages.callRing,
        payload: { ...payload, inflowSourceId: null, inflowSourceName: null },
      });

      expect(call().querySelector('.ident__sub')).toHaveTextContent('유입 경로 없음0507-1234-5678');
    });
  });

  describe('상태가 바뀔 때', () => {
    it('다른 자리로 넘어가면 "넘어감"과 지금 울리는 자리를 보인다', async () => {
      const { app } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing);

      await receive(app, MY_CALLS, serverMessages.callPassed);
      await receive(app, LIVE_CALLS, {
        ...serverMessages.liveUpsert,
        payload: {
          ...serverMessages.liveUpsert.payload,
          currentPhoneLabel: '자리 3',
          currentUserName: '박상담',
        },
      });

      expect(call()).toHaveAttribute('data-status', 'PASSED');
      expect(status()).toHaveTextContent('넘어감자리 3 · 박상담');
    });

    it('받으면 "받음"과 받은 사람을, 못 받고 끝나면 "부재중"을 보인다', async () => {
      const { app } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callRingBare);

      await receive(app, MY_CALLS, serverMessages.callEnded, serverMessages.callEndedMissed);

      // 앞에 나온 것은 나중에 울린 104(부재중)다.
      expect(status()).toHaveTextContent('부재중');

      act(() => {
        app.desk.tabs.select(101);
      });

      expect(call()).toHaveAttribute('data-status', 'ANSWERED');
      expect(status()).toHaveTextContent('받음김상담');
    });

    it('휴대폰으로 받은 전화는 받은 사람 대신 "휴대폰"이라고 적는다', async () => {
      const { app } = await renderDesk();
      const { payload } = serverMessages.callEnded;

      await receive(app, MY_CALLS, serverMessages.callRing, {
        ...serverMessages.callEnded,
        payload: { ...payload, answeredByName: null, answeredVia: 'MOBILE' },
      });

      expect(status()).toHaveTextContent('받음휴대폰');
    });
  });

  describe('명령', () => {
    it('번호를 복사하고 복사했다고 알린다', async () => {
      const { app, user } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing);

      await user.click(within(call()).getByRole('button', { name: /번호 복사/ }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
    });

    it('인사말을 복사한다. 인사말 옆의 단추로도 된다', async () => {
      const { app, user } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing);

      await user.click(within(call()).getAllByRole('button', { name: /인사말 복사/ })[0] ?? call());

      await expect(navigator.clipboard.readText()).resolves.toBe(
        '안녕하세요, 가브랜드 광주 상담팀입니다.',
      );
      expect(within(call()).getAllByRole('button', { name: /인사말 복사/ })).toHaveLength(2);
    });

    it('"기록 검색"은 이 번호로 검색 화면에 간다', async () => {
      const { app, user } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing);

      await user.click(within(call()).getByRole('link', { name: /기록 검색/ }));

      expect(currentUrl(app.router)).toBe('/search?callerNumber=01012345678');
    });

    it('"더 보기"에서 이 번호 기록을 검색하거나 탭을 닫는다', async () => {
      const { app, user } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing);

      await user.click(within(call()).getByRole('button', { name: '더 보기' }));

      expect(
        await screen.findByRole('menuitem', { name: '이 번호 기록 검색' }),
      ).toBeInTheDocument();

      await user.click(screen.getByRole('menuitem', { name: /탭 닫기/ }));

      expect(screen.queryByRole('article')).toBeNull();
      expect(screen.getByText('대기 중')).toBeInTheDocument();
    });
  });

  describe('지난 통화', () => {
    it('목록에서 고르면 언제 · 얼마나 통화했고 누가 받았는지를 보인다', async () => {
      const { user } = await renderDesk();

      await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));
      await settle();

      expect(call()).toHaveAttribute('data-status', 'ANSWERED');
      expect(status()).toHaveTextContent(/받음.*3분 2초김상담/);
      expect(call().querySelector('.ident__hero')).toHaveTextContent('가브랜드광주북구');
      expect(call().querySelector('.ident__caller')).toHaveTextContent('010-1234-56784번째 문의');
    });

    it('받은 사람 · 받은 자리 · 통화 시간과 울린 순서를 보인다. 받은 자리에는 "받음"이 붙는다', async () => {
      const { user } = await renderDesk();

      await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));
      await settle();

      expect(call().querySelector('.dl')).toHaveTextContent(
        '받은 사람김상담고치기받은 자리자리 2070-1234-0002통화 시간3분 2초확인수신 이력',
      );
      const rings = [...call().querySelectorAll('.timeline__item')];

      expect(rings.map((ring) => ring.getAttribute('data-answered'))).toStrictEqual([
        'false',
        'true',
      ]);
      expect(rings[0]).toHaveTextContent('자리 1');
      expect(rings[1]).toHaveTextContent('자리 2 · 김상담받음');
      expect(within(call()).getByRole('link', { name: /이 번호 기록 4건/ })).toHaveAttribute(
        'href',
        '/search?callerNumber=01012345678',
      );
    });

    it('받아 오는 동안에는 불러오는 표시를, 못 받았으면 다시 불러오는 단추를 보인다', async () => {
      const { app, user } = await renderDesk();
      let answer: (response: Response) => void = () => undefined;
      app.server.on(
        'GET',
        DETAIL,
        async () =>
          new Promise<Response>((resolve) => {
            answer = resolve;
          }),
      );

      await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));

      expect(screen.getByRole('status', { name: '불러오는 중' })).toBeInTheDocument();

      answer(json(500, { success: false, errorCode: 'INTERNAL_SERVER_ERROR', message: '오류' }));
      await settle();

      expect(screen.getByText('통화를 불러오지 못했어요')).toBeInTheDocument();

      app.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      await user.click(screen.getByRole('button', { name: '다시 불러오기' }));
      await settle();

      expect(call()).toHaveAttribute('data-status', 'ANSWERED');
    });
  });
});
