import { json, serverMessages, serverResponses } from '@desk/api/testing';
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { setUpDeskApp } from './test-desk';

import type { TestApp } from '../test-app';
import type { DeskAppOptions } from './test-desk';

async function renderDesk(options: DeskAppOptions = {}): Promise<TestApp> {
  const app = setUpDeskApp(options);
  app.server.on('GET', '/v1/desk/calls/101', () => json(200, serverResponses.callDetail));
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

function tabs(): HTMLElement[] {
  return screen.queryAllByRole('tab');
}

// 탭을 "이름" 으로, 앞에 나온 탭에는 * 를 붙여 적는다.
function tabNames(): string[] {
  return tabs().map(
    (tab) => `${tab.textContent}${tab.getAttribute('aria-selected') === 'true' ? ' *' : ''}`,
  );
}

function rail(): HTMLElement {
  return screen.getByRole('navigation', { name: '메뉴' });
}

describe('통화 탭', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('열린 통화가 없으면 탭 줄 없이 대기 화면을 보인다', async () => {
    await renderDesk();

    expect(screen.queryByRole('tablist')).toBeNull();
    expect(screen.getByText('대기 중')).toBeInTheDocument();
  });

  it('내 자리가 울리면 탭이 열리고 앞으로 나온다. 탭에는 지역과 번호 끝 네 자리를 적는다', async () => {
    const app = await renderDesk();

    await receive(app, MY_CALLS, serverMessages.callRing);

    expect(screen.getByRole('tablist', { name: '열린 통화' })).toBeInTheDocument();
    expect(tabNames()).toStrictEqual(['광주5678 *']);
    expect(tabs()[0]).toHaveAttribute('title', '010-1234-5678');
  });

  it('지역을 모르거나 번호를 숨긴 전화는 그렇게 적는다', async () => {
    const app = await renderDesk();

    await receive(app, MY_CALLS, serverMessages.callRingBare);

    expect(tabNames()).toStrictEqual(['지역 모름표시 제한 *']);
    expect(tabs()[0]).toHaveAttribute('title', '번호 표시 제한');
  });

  it('탭 앞의 점이 통화의 상태를 알린다: 울림 · 넘어감 · 받음 · 부재중', async () => {
    const app = await renderDesk();
    const dot = (): string => tabs()[0]?.querySelector('.dot')?.className ?? '';

    await receive(app, MY_CALLS, serverMessages.callRing);

    expect(dot()).toBe('dot dot--ring dot--live');

    await receive(app, MY_CALLS, serverMessages.callPassed);

    expect(dot()).toBe('dot');

    await receive(app, MY_CALLS, serverMessages.callEnded);

    expect(dot()).toBe('dot dot--ok');

    await receive(app, MY_CALLS, {
      ...serverMessages.callEndedMissed,
      payload: { ...serverMessages.callEndedMissed.payload, callId: 101 },
    });

    expect(dot()).toBe('dot dot--miss');
  });

  it('목록에서 연 지난 통화의 탭에는 점 대신 기록 표시가 붙는다', async () => {
    const user = userEvent.setup();
    await renderDesk();

    await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));

    expect(tabNames()).toStrictEqual(['광주5678 *']);
    expect(tabs()[0]?.querySelector('.calltab__icon')).not.toBeNull();
    expect(tabs()[0]?.querySelector('.dot')).toBeNull();
  });

  it('지난 통화를 보는 중에 전화가 울리면 그 탭이 앞으로 나오고, 누르면 돌아간다', async () => {
    const user = userEvent.setup();
    const app = await renderDesk();
    await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));

    await receive(app, MY_CALLS, serverMessages.callRingBare);

    expect(tabNames()).toStrictEqual(['광주5678', '지역 모름표시 제한 *']);

    await user.click(tabs()[0] ?? rail());

    expect(tabNames()).toStrictEqual(['광주5678 *', '지역 모름표시 제한']);
    expect(screen.getByRole('article')).toHaveAccessibleName('010-1234-5678 통화');
  });

  describe('닫기 · 넘기기', () => {
    async function twoTabs(): Promise<TestApp> {
      const app = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callRingBare);
      return app;
    }

    it('탭의 닫기 단추로 닫는다. 통화는 끝나도 닫기 전까지 남는다', async () => {
      const user = userEvent.setup();
      const app = await twoTabs();
      await receive(app, MY_CALLS, serverMessages.callEnded);

      expect(tabs()).toHaveLength(2);

      await user.click(within(tabs()[0] ?? rail()).getByRole('button', { name: '탭 닫기' }));

      expect(tabNames()).toStrictEqual(['지역 모름표시 제한 *']);
    });

    it('Ctrl+W 로 앞에 나온 탭을 닫는다. 마지막 탭을 닫으면 대기 화면이다', async () => {
      const user = userEvent.setup();
      await twoTabs();

      await user.keyboard('{Control>}w{/Control}');

      expect(tabNames()).toStrictEqual(['광주5678 *']);

      await user.keyboard('{Control>}w{/Control}');

      expect(tabs()).toHaveLength(0);
      expect(screen.getByText('대기 중')).toBeInTheDocument();
    });

    it('오른쪽 클릭 메뉴로 그 탭을 닫거나, 그 탭만 남기고 닫는다', async () => {
      const user = userEvent.setup();
      await twoTabs();

      fireEvent.contextMenu(tabs()[0] ?? rail());

      expect(await screen.findByRole('menuitem', { name: /^닫기/ })).toHaveTextContent('Ctrl+W');

      await user.click(screen.getByRole('menuitem', { name: '다른 탭 닫기' }));

      expect(tabNames()).toStrictEqual(['광주5678 *']);

      fireEvent.contextMenu(tabs()[0] ?? rail());

      expect(await screen.findByRole('menuitem', { name: '다른 탭 닫기' })).toHaveAttribute(
        'aria-disabled',
        'true',
      );

      await user.click(screen.getByRole('menuitem', { name: /^닫기/ }));

      expect(tabs()).toHaveLength(0);
    });

    it('가운데 단추(휠)로 눌러 닫는다', async () => {
      await twoTabs();

      fireEvent(tabs()[0] ?? rail(), new MouseEvent('auxclick', { bubbles: true, button: 1 }));

      expect(tabNames()).toStrictEqual(['지역 모름표시 제한 *']);
    });

    it('Ctrl+Tab 으로 다음 탭, Ctrl+Shift+Tab 으로 이전 탭으로 간다', async () => {
      const user = userEvent.setup();
      await twoTabs();

      await user.keyboard('{Control>}{Tab}{/Control}');

      expect(tabNames()).toStrictEqual(['광주5678 *', '지역 모름표시 제한']);

      await user.keyboard('{Control>}{Shift>}{Tab}{/Shift}{/Control}');

      expect(tabNames()).toStrictEqual(['광주5678', '지역 모름표시 제한 *']);
    });

    it('탭에 초점을 두고 Enter 나 스페이스를 눌러 고른다', async () => {
      const user = userEvent.setup();
      await twoTabs();

      tabs()[0]?.focus();
      await user.keyboard('{Enter}');

      expect(tabNames()).toStrictEqual(['광주5678 *', '지역 모름표시 제한']);
    });

    it('Ctrl+Shift+C 로 앞에 나온 통화의 번호를 복사한다', async () => {
      const user = userEvent.setup();
      await twoTabs();
      await user.click(tabs()[0] ?? rail());

      await user.keyboard('{Control>}{Shift>}c{/Shift}{/Control}');

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
    });
  });

  it('다른 화면에 갔다 와도 열어 둔 탭과 앞에 나온 탭이 그대로다', async () => {
    const user = userEvent.setup();
    const app = await renderDesk();
    await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callRingBare);
    await user.click(tabs()[0] ?? rail());

    await user.click(within(rail()).getByRole('link', { name: /수신 기록/ }));
    await user.click(within(rail()).getByRole('link', { name: /상담/ }));

    expect(tabNames()).toStrictEqual(['광주5678 *', '지역 모름표시 제한']);
  });
});

describe('대기 화면', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('내 자리와 오늘 내가 받은 전화 수 · 통화 시간 · 부재중 수를 보인다', async () => {
    await renderDesk();

    const idle = screen.getByText('대기 중').closest('.idle');

    expect(idle).toHaveTextContent('자리 2 · 070-1234-0002');
    // 견본: 내가 받은 101 은 3분 2초 통화했고, 103 은 부재중이다.
    expect(
      [...(idle?.querySelectorAll('.stat') ?? [])].map((stat) => stat.textContent),
    ).toStrictEqual(['내가 받은 전화1통', '통화 시간3분', '부재중1통']);
  });
});
