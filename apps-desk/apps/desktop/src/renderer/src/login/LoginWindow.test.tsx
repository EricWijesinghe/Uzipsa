import { failure, json, serverResponses, success } from '@desk/api/testing';
import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop } from '../test-setup';

import type { TestApp } from '../test-app';

const LOGIN = '/v1/auth/staff/login';
const VERIFY = '/v1/auth/staff/login/verify';
const REMEMBERED_KEY = 'counselor.login.remembered-id';

// 로그인한 적 없는 PC 에서 앱을 켠다.
async function renderLogin(): Promise<TestApp> {
  const app = createTestApp({ refreshToken: null });
  render(app.element);
  await app.start();
  return app;
}

function idBox(): HTMLElement {
  return screen.getByRole('textbox', { name: '이메일' });
}
function passwordBox(): HTMLElement {
  return screen.getByLabelText('비밀번호');
}

describe('로그인', () => {
  it('아이디와 비밀번호로 로그인하면 상담 창으로 바뀐다', async () => {
    const user = userEvent.setup();
    const app = await renderLogin();

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'password1{Enter}');

    expect(await screen.findByRole('navigation', { name: '메뉴' })).toBeInTheDocument();
    expect(app.server.requests[0]).toMatchObject({
      path: LOGIN,
      authorization: null,
      body: { email: 'agent02', password: 'password1' },
    });
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('main');
    expect(screen.getByRole('button', { name: '김상담 메뉴' })).toBeInTheDocument();
  });

  it('처음에는 아이디 칸에 초점이 가고 "아이디 기억"은 꺼져 있다', async () => {
    await renderLogin();

    expect(idBox()).toHaveFocus();
    expect(screen.getByRole('checkbox', { name: '아이디 기억' })).not.toBeChecked();
  });

  it('기억해 둔 아이디를 채워 주고 비밀번호부터 치게 한다', async () => {
    window.localStorage.setItem(REMEMBERED_KEY, 'agent02');
    await renderLogin();

    expect(idBox()).toHaveValue('agent02');
    expect(passwordBox()).toHaveFocus();
    expect(screen.getByRole('checkbox', { name: '아이디 기억' })).toBeChecked();
  });

  it('"아이디 기억"을 켜고 로그인하면 아이디를 기억하고, 끄고 로그인하면 지운다', async () => {
    const user = userEvent.setup();
    await renderLogin();

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'password1');
    await user.click(screen.getByRole('checkbox', { name: '아이디 기억' }));
    await user.click(screen.getByRole('button', { name: '로그인' }));
    await screen.findByRole('navigation', { name: '메뉴' });

    expect(window.localStorage.getItem(REMEMBERED_KEY)).toBe('agent02');
  });

  it('기억을 끄고 로그인하면 기억해 둔 아이디를 지운다', async () => {
    const user = userEvent.setup();
    window.localStorage.setItem(REMEMBERED_KEY, 'agent02');
    await renderLogin();

    await user.click(screen.getByRole('checkbox', { name: '아이디 기억' }));
    await user.type(passwordBox(), 'password1{Enter}');
    await screen.findByRole('navigation', { name: '메뉴' });

    expect(window.localStorage.getItem(REMEMBERED_KEY)).toBeNull();
  });

  it('아이디나 비밀번호가 틀리면 한 줄로 알리고 비밀번호 칸에 표시한다. 로그인 창에 머문다', async () => {
    const user = userEvent.setup();
    const app = await renderLogin();
    app.server.on('POST', LOGIN, () => failure(401, 'UNAUTHORIZED'));

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'wrong-password1{Enter}');

    expect(await screen.findByRole('alert')).toHaveTextContent(
      '이메일 또는 비밀번호가 맞지 않아요',
    );
    expect(passwordBox()).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByRole('button', { name: '로그인' })).not.toHaveAttribute('data-loading');
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('login');
    expect(window.localStorage.getItem(REMEMBERED_KEY)).toBeNull();
  });

  it.each([['RATE_LIMITED', 429, '여러 번 틀려서 잠시 잠겼어요. 잠시 후 다시 해 주세요']])(
    '%s 는 그 사정을 알린다',
    async (code, status, text) => {
      const user = userEvent.setup();
      const app = await renderLogin();
      app.server.on('POST', LOGIN, () => failure(status, code));

      await user.type(idBox(), 'agent05');
      await user.type(passwordBox(), 'password1{Enter}');

      expect(await screen.findByRole('alert')).toHaveTextContent(text);
      expect(passwordBox()).not.toHaveAttribute('aria-invalid', 'true');
    },
  );

  it('2단계 인증 계정은 인증 코드 칸이 열리고, 코드를 넣으면 로그인을 마친다', async () => {
    const user = userEvent.setup();
    const app = await renderLogin();
    app.server.on('POST', LOGIN, () =>
      success({ mfaRequired: true, mfaToken: 'mfa-1', methods: ['totp'], enrol: false }),
    );
    app.server.on('POST', VERIFY, () => json(200, serverResponses.login));

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'password1{Enter}');

    expect(await screen.findByRole('status')).toHaveTextContent('인증 앱의 6자리 코드');
    const code = screen.getByRole('textbox', { name: '인증 코드' });
    expect(code).toHaveFocus();
    await user.type(code, '12a3456{Enter}');

    expect(await screen.findByRole('navigation', { name: '메뉴' })).toBeInTheDocument();
    expect(app.server.requests.find((r) => r.path === VERIFY)?.body).toStrictEqual({
      mfaToken: 'mfa-1',
      code: '123456',
    });
  });

  it('서버에 닿지 못하면 그렇게 알린다', async () => {
    const user = userEvent.setup();
    const app = await renderLogin();
    app.server.on('POST', LOGIN, async () => Promise.reject(new TypeError('fetch failed')));

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'password1{Enter}');

    expect(await screen.findByRole('alert')).toHaveTextContent('연결하지 못했어요');
  });

  it('보내는 동안 다시 눌러도 한 번만 보낸다', async () => {
    const user = userEvent.setup();
    const app = await renderLogin();
    let respond: (response: Response) => void = () => undefined;
    app.server.on(
      'POST',
      LOGIN,
      async () =>
        new Promise<Response>((resolve) => {
          respond = resolve;
        }),
    );

    await user.type(idBox(), 'agent02');
    await user.type(passwordBox(), 'password1{Enter}');
    await user.click(screen.getByRole('button', { name: '로그인' }));
    await user.keyboard('{Enter}');

    expect(app.server.count('POST', LOGIN)).toBe(1);
    expect(screen.getByRole('button', { name: '로그인' })).toHaveAttribute('data-loading', 'true');

    respond(json(200, serverResponses.login));
    expect(await screen.findByRole('navigation', { name: '메뉴' })).toBeInTheDocument();
  });

  it('눈 모양 단추로 비밀번호를 보였다 가렸다 한다', async () => {
    const user = userEvent.setup();
    await renderLogin();
    await user.type(passwordBox(), 'password1');

    await user.click(screen.getByRole('button', { name: '비밀번호 보기' }));
    expect(passwordBox()).toHaveAttribute('type', 'text');

    await user.click(screen.getByRole('button', { name: '비밀번호 가리기' }));
    expect(passwordBox()).toHaveAttribute('type', 'password');
  });

  it('비밀번호를 잊었으면 관리자에게 요청하라고 알린다', async () => {
    const user = userEvent.setup();
    await renderLogin();

    await user.click(screen.getByRole('button', { name: '비밀번호를 잊었어요' }));

    expect(screen.getByRole('status')).toHaveTextContent(
      '관리자에게 비밀번호 초기화를 요청해 주세요',
    );
  });

  it('창 아래에 버전을 보인다', async () => {
    await renderLogin();

    expect(await screen.findByText('1.2.3')).toBeInTheDocument();
  });
});
