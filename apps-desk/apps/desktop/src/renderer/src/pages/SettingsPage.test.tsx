import { failure, json, serverResponses } from '@desk/api/testing';
import { setLang } from '@desk/ui';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, describe, expect, it } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop } from '../test-setup';

import type { TestApp } from '../test-app';

async function renderSettings(): Promise<TestApp> {
  const app = createTestApp({ path: '/settings' });
  render(app.element);
  await app.start();
  return app;
}

function settings(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.settings');
  if (element === null) {
    throw new Error('설정 화면이 그려지지 않았다');
  }
  return element;
}

describe('설정', () => {
  it('내 이름 · 아이디 · 권한과 내 자리를 보인다', async () => {
    await renderSettings();

    expect(settings()).toHaveTextContent('김상담');
    expect(settings()).toHaveTextContent('agent02 · 상담사');
    expect(settings()).toHaveTextContent('자리 2 · 070-1234-0002');
  });

  it('배정된 자리가 없으면 없다고 보인다', async () => {
    const app = createTestApp({ path: '/settings' });
    app.server.on('GET', '/v1/desk/me', () =>
      json(200, { success: true, data: { ...serverResponses.me.data, role: 'ADMIN', phones: [] } }),
    );
    render(app.element);
    await app.start();

    expect(settings()).toHaveTextContent('agent02 · 관리자');
    expect(settings()).toHaveTextContent('내 자리없음');
  });

  it('버전을 보인다', async () => {
    await renderSettings();

    expect(await within(settings()).findByText('1.2.3')).toBeInTheDocument();
  });

  it('"연결 기록"의 "폴더 열기"를 누르면 탐색기로 기록 폴더를 연다', async () => {
    const user = userEvent.setup();
    await renderSettings();
    const row = within(settings()).getByText('연결 기록').closest<HTMLElement>('.setting');

    await user.click(within(row ?? settings()).getByRole('button', { name: '폴더 열기' }));

    expect(row).not.toBeNull();
    expect(desktop.openLogFolder).toHaveBeenCalledOnce();
    expect(desktop.openRecordingFolder).not.toHaveBeenCalled();
  });

  it('로그아웃하면 로그인 창으로 바뀐다', async () => {
    const user = userEvent.setup();
    const app = await renderSettings();

    await user.click(within(settings()).getByRole('button', { name: '로그아웃' }));

    expect(await screen.findByRole('button', { name: '로그인' })).toBeInTheDocument();
    expect(app.server.count('POST', '/v1/auth/logout')).toBe(1);
  });
});

// 주소에는 검색어 · 날짜가 실려 있다. 남겨 두면 다음에 로그인한 사람에게 앞사람이 찾던 것이 되살아난다.
describe('로그인이 풀릴 때의 주소', () => {
  it('검색하던 채로 로그아웃하면 주소가 상담 화면으로 돌아간다', async () => {
    const app = createTestApp({ path: '/search?q=01011112222' });
    render(app.element);
    await app.start();

    await act(async () => app.auth.logout());

    expect(await screen.findByRole('button', { name: '로그인' })).toBeInTheDocument();
    await waitFor(() => {
      expect(app.router.state.location).toMatchObject({ pathname: '/', search: '' });
    });
  });

  it('세션이 끊겨 로그인 창으로 돌아갈 때도 주소를 돌린다', async () => {
    const app = createTestApp({ path: '/history?from=2026-11-01&to=2026-11-03' });
    render(app.element);
    await app.start();
    app.server.on('POST', '/v1/auth/refresh', () => failure(401, 'INVALID_REFRESH_TOKEN'));
    app.server.on('GET', '/v1/desk/me', () => failure(401, 'INVALID_TOKEN'));

    await act(async () => app.auth.refreshProfile());

    expect(await screen.findByRole('button', { name: '로그인' })).toBeInTheDocument();
    await waitFor(() => {
      expect(app.router.state.location).toMatchObject({ pathname: '/', search: '' });
    });
  });
});

describe('Windows 시작 때 자동 실행', () => {
  it('지금 값을 스위치에 보이고, 바꾸면 운영체제에 남은 값으로 맞춘다', async () => {
    const user = userEvent.setup();
    await renderSettings();
    const toggle = await screen.findByRole('switch', { name: 'Windows 시작 때 자동 실행' });

    expect(toggle).toBeChecked();

    await user.click(toggle);

    expect(desktop.setAutoStart).toHaveBeenCalledExactlyOnceWith(false);
    expect(toggle).not.toBeChecked();
  });

  it('개발 중에는 바꿀 수 없다: 꺼진 채 잠겨 있다', async () => {
    desktop.getAutoStart.mockResolvedValue({ available: false, enabled: false });
    await renderSettings();
    const toggle = await screen.findByRole('switch', { name: 'Windows 시작 때 자동 실행' });

    expect(toggle).not.toBeChecked();
    expect(toggle).toBeDisabled();
  });
});

describe('언어', () => {
  afterEach(() => {
    act(() => {
      setLang('ko');
    });
  });

  it('처음에는 운영체제 언어와 상관없이 한국어다', async () => {
    await renderSettings();

    expect(navigator.language).toMatch(/^en/);
    expect(screen.getByRole('radio', { name: '한국어' })).toBeChecked();
    expect(settings()).toHaveTextContent('설정');
  });

  it('영어를 고르면 다시 켜지 않아도 바로 영어로 바뀌고, 고른 것을 이 PC 에 남긴다', async () => {
    const user = userEvent.setup();
    await renderSettings();

    await user.click(screen.getByRole('radio', { name: 'English' }));

    expect(await within(settings()).findByText('Settings')).toBeInTheDocument();
    expect(settings()).toHaveTextContent('agent02 · Counselor');
    expect(screen.getByRole('radio', { name: 'English' })).toBeChecked();
    expect(window.localStorage.getItem('desk.language')).toBe('en');
  });
});
