import { render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { act } from 'react';
import { beforeEach, describe, expect, it } from 'vitest';

import { createTestApp, currentUrl, resizeWindow } from '../test-app';
import { desktop } from '../test-setup';

import type { TestApp } from '../test-app';

// 김상담(agent02, 자리 2)이 로그인돼 있는 PC 에서 앱을 켠다.
async function renderApp(path: string): Promise<TestApp> {
  const app = createTestApp({ path });
  render(app.element);
  await app.start();
  return app;
}

function shell(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.win');
  if (element === null) {
    throw new Error('창 틀이 그려지지 않았다');
  }
  return element;
}

describe('창 틀', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('메뉴에 상담 · 수신 기록 · 검색 · 설정이 있고, 지금 화면에 표시가 붙는다', async () => {
    await renderApp('/history');

    const menu = within(screen.getByRole('navigation', { name: '메뉴' }));

    expect(menu.getAllByRole('link').map((link) => link.textContent)).toStrictEqual([
      '상담',
      '수신 기록',
      '검색',
      '설정',
    ]);
    expect(menu.getByRole('link', { name: '수신 기록' })).toHaveAttribute('aria-current', 'page');
    expect(menu.getByRole('link', { name: '상담' })).not.toHaveAttribute('aria-current');
    expect(screen.getByRole('heading', { level: 1, name: '수신 기록' })).toBeInTheDocument();
  });

  it('메뉴를 누르면 일하는 영역만 그 화면으로 바뀐다', async () => {
    const user = userEvent.setup();
    const { router } = await renderApp('/');

    await user.click(screen.getByRole('link', { name: '설정' }));

    expect(currentUrl(router)).toBe('/settings');
    expect(screen.getByRole('heading', { level: 1, name: '설정' })).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: '메뉴' })).toBeInTheDocument();
  });

  it('Ctrl+1~3 으로 화면을 옮긴다. 글을 쓰는 중에도 듣는다', async () => {
    const user = userEvent.setup();
    const { router } = await renderApp('/');

    await user.keyboard('{Control>}2{/Control}');
    expect(currentUrl(router)).toBe('/history');

    await user.click(screen.getByRole('searchbox', { name: '번호나 메모로 검색' }));
    await user.keyboard('{Control>}3{/Control}');
    expect(currentUrl(router)).toBe('/search');

    await user.keyboard('{Control>}1{/Control}');
    expect(currentUrl(router)).toBe('/');
  });

  it('Ctrl 없이 누른 숫자나 Ctrl+Alt 조합은 화면을 옮기지 않는다', async () => {
    const user = userEvent.setup();
    const { router } = await renderApp('/');

    await user.keyboard('2');
    await user.keyboard('{Control>}{Alt>}2{/Alt}{/Control}');
    await user.keyboard('{Control>}9{/Control}');

    expect(currentUrl(router)).toBe('/');
  });

  it('Ctrl+K 를 누르면 검색 칸으로 가고 적혀 있던 글이 통째로 골라진다', async () => {
    const user = userEvent.setup();
    await renderApp('/search?q=1234');
    const box = screen.getByRole<HTMLInputElement>('searchbox', { name: '번호나 메모로 검색' });

    await user.keyboard('{Control>}k{/Control}');

    expect(box).toHaveFocus();
    expect([box.selectionStart, box.selectionEnd]).toStrictEqual([0, 4]);
  });

  it('검색 칸에서 Enter 를 누르면 검색 화면으로 간다. 앞뒤 공백은 떼고, 비어 있으면 검색어 없이 간다', async () => {
    const user = userEvent.setup();
    const { router } = await renderApp('/');
    const box = (): HTMLElement => screen.getByRole('searchbox', { name: '번호나 메모로 검색' });

    await user.type(box(), '  32평 견적 {Enter}');
    expect(currentUrl(router)).toBe('/search?q=32%ED%8F%89%20%EA%B2%AC%EC%A0%81');
    expect(box()).toHaveValue('32평 견적');

    await user.clear(box());
    await user.type(box(), '{Enter}');
    expect(currentUrl(router)).toBe('/search');
  });

  it('검색 칸에서 Esc 를 누르면 칸에서 나온다', async () => {
    const user = userEvent.setup();
    await renderApp('/');
    const box = screen.getByRole('searchbox', { name: '번호나 메모로 검색' });

    await user.click(box);
    await user.keyboard('{Escape}');

    expect(box).not.toHaveFocus();
  });

  it('창 폭이 바뀌면 단계를 바꿔 스타일이 칸을 접게 한다', async () => {
    await renderApp('/');

    expect(shell()).toHaveAttribute('data-bp', 'wide');

    resizeWindow(1000);
    expect(shell()).toHaveAttribute('data-bp', 'mid');

    resizeWindow(800);
    expect(shell()).toHaveAttribute('data-bp', 'narrow');

    resizeWindow(680);
    expect(shell()).toHaveAttribute('data-bp', 'compact');
  });

  it('가려져 있는 동안 창 크기가 바뀌어 알림을 못 받았어도, 다시 보일 때 단계를 맞춘다', async () => {
    await renderApp('/');

    act(() => {
      window.innerWidth = 800;
      document.dispatchEvent(new Event('visibilitychange'));
    });

    expect(shell()).toHaveAttribute('data-bp', 'narrow');
  });

  it('운영체제를 창에 적어 둔다 — 창 단추 자리가 운영체제마다 다르다', async () => {
    await renderApp('/');

    expect(shell()).toHaveAttribute('data-platform', 'win32');
  });

  it('상태 표시줄에 앱 버전을 보인다', async () => {
    await renderApp('/');

    expect(await screen.findByText('1.2.3')).toBeInTheDocument();
  });

  it('로그인한 사람의 자리와 이름을 제목 표시줄 · 상태 표시줄에 보인다', async () => {
    await renderApp('/');

    expect(document.querySelector('.titlebar__seat')).toHaveTextContent('자리 2');
    expect(screen.getByRole('button', { name: '김상담 메뉴' })).toHaveTextContent('김');
    expect(document.querySelector('.statusbar')).toHaveTextContent('자리 2 · 070-1234-0002');
    expect(document.querySelector('.statusbar')).toHaveTextContent('김상담');
  });

  it('상담 창 모양으로 뜬다', async () => {
    await renderApp('/');

    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('main');
  });
});

describe('내 메뉴', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('설정으로 간다', async () => {
    const user = userEvent.setup();
    const { router } = await renderApp('/');

    await user.click(screen.getByRole('button', { name: '김상담 메뉴' }));
    await user.click(await screen.findByRole('menuitem', { name: '설정' }));

    expect(currentUrl(router)).toBe('/settings');
  });

  it('맨 위에 이름과 아이디가 보인다(누를 수 없다)', async () => {
    const user = userEvent.setup();
    await renderApp('/');

    await user.click(screen.getByRole('button', { name: '김상담 메뉴' }));

    expect(await screen.findByRole('menuitem', { name: '김상담 · agent02' })).toHaveAttribute(
      'aria-disabled',
      'true',
    );
  });

  it('밝은 테마 하나뿐이라 창 단추의 색을 밝게 맞추고 테마 메뉴는 없다', async () => {
    const user = userEvent.setup();
    await renderApp('/');

    expect(desktop.setWindowTheme).toHaveBeenLastCalledWith('light');

    await user.click(screen.getByRole('button', { name: '김상담 메뉴' }));
    await screen.findByRole('menuitem', { name: '설정' });
    expect(screen.queryByRole('menuitemradio', { name: '어둡게' })).not.toBeInTheDocument();
  });

  it('로그아웃하면 서버에 알리고 로그인 창으로 바뀐다', async () => {
    const user = userEvent.setup();
    const { server } = await renderApp('/history');

    await user.click(screen.getByRole('button', { name: '김상담 메뉴' }));
    await user.click(await screen.findByRole('menuitem', { name: '로그아웃' }));

    expect(await screen.findByRole('button', { name: '로그인' })).toBeInTheDocument();
    expect(server.count('POST', '/v1/auth/logout')).toBe(1);
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('login');
    expect(screen.queryByRole('navigation', { name: '메뉴' })).not.toBeInTheDocument();
  });
});
