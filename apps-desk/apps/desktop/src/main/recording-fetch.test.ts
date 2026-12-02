import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CENTREX_LOGIN_URL } from './centrex-pages';
import {
  ACCOUNT,
  CAPTCHA_PAGE,
  downloadUrlOf,
  FakeCentrex,
  FILE,
  LIST_URL,
  listPage,
  LOGIN_PAGE,
  MAIN_PAGE,
} from './fake-centrex';
import { createRecordingFetch, FETCH_EVERY_MS, UNREACHABLE_RETRY_MS } from './recording-fetch';

import type { RecordingFetch } from './recording-fetch-types';

describe('녹음 파일 받기 — 로그인', () => {
  let centrex: FakeCentrex;
  let fetch: RecordingFetch;

  // 걸어 둔 일이 다 끝나게 한다.
  async function settle(): Promise<void> {
    await vi.advanceTimersByTimeAsync(0);
  }

  async function human(page: Parameters<FakeCentrex['human']>[0]): Promise<void> {
    centrex.human(page);
    await settle();
  }

  beforeEach(() => {
    vi.useFakeTimers();
    centrex = new FakeCentrex();
    fetch = createRecordingFetch({
      browser: centrex.browser,
      files: centrex.files,
      onState: (state) => centrex.states.push(state),
      log: (text) => centrex.logs.push(text),
    });
  });

  afterEach(() => {
    fetch.stop();
    vi.useRealTimers();
  });

  describe('보안문자', () => {
    it('로그인하면 보안문자 화면이 나온다. 인증 창을 보이고 사람을 기다린다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;

      fetch.start(ACCOUNT);
      await settle();

      expect(centrex.states).toStrictEqual([{ phase: 'signingIn' }, { phase: 'needsCaptcha' }]);
      expect(centrex.shown).toBe(1);
      // 아이디와 비밀번호는 로그인 화면의 칸에만 넣는다. 기록에는 남기지 않는다.
      expect(centrex.ran).toHaveLength(1);
      expect(centrex.ran[0]).toContain('"pw-1234"');
      expect(centrex.logged()).not.toContain('pw-1234');
    });

    it('보안문자 화면에 무엇이 놓여 있는지를 처음 한 번 연결 기록에 남긴다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      fetch.start(ACCOUNT);
      await settle();

      await human(CAPTCHA_PAGE);
      fetch.resume();

      expect(centrex.logs).toStrictEqual(['보안문자 화면 <img src="captcha.php">']);
    });

    it('보안문자를 기다리는 동안에는 창을 건드리지 않는다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      fetch.start(ACCOUNT);
      await settle();
      const opened = centrex.opened.length;

      fetch.fetchSoon();
      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS * 3);

      expect(centrex.opened).toHaveLength(opened);
    });

    it('사람이 보안문자를 넣으면 녹취 목록을 읽고, 창을 감추고, 없는 파일을 받는다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      centrex.opens.set(LIST_URL, listPage(FILE));
      fetch.start(ACCOUNT);
      await settle();

      await human(MAIN_PAGE);

      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
      expect(centrex.hidden).toBeGreaterThan(0);
      expect(centrex.downloaded).toStrictEqual([[downloadUrlOf(FILE), `${FILE}.part`]]);
      expect(centrex.saved.has(FILE)).toBe(true);
    });

    it('보안문자를 틀리게 넣어 같은 화면이 다시 뜨면 그대로 기다린다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      fetch.start(ACCOUNT);
      await settle();
      const opened = centrex.opened.length;

      await human(CAPTCHA_PAGE);

      expect(fetch.getState()).toStrictEqual({ phase: 'needsCaptcha' });
      expect(centrex.opened).toHaveLength(opened);
    });

    it('보안문자 없이 바로 들어가지면 창을 보이지 않고 받는다', async () => {
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, listPage(FILE));

      fetch.start(ACCOUNT);
      await settle();

      expect(centrex.states).toStrictEqual([{ phase: 'signingIn' }, { phase: 'ready' }]);
      expect(centrex.shown).toBe(0);
      expect(centrex.saved.has(FILE)).toBe(true);
    });

    it('로그인해 둔 것이 살아 있으면 로그인 칸을 채우지 않는다', async () => {
      centrex.opens.set(CENTREX_LOGIN_URL, MAIN_PAGE);
      centrex.opens.set(LIST_URL, listPage());

      fetch.start(ACCOUNT);
      await settle();

      expect(centrex.ran).toHaveLength(0);
      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
    });
  });

  describe('로그인이 안 될 때', () => {
    it('로그인 화면에 그대로면 거절된 것이다. 다시 로그인하지 않는다 — 잇달아 틀리면 번호가 잠긴다', async () => {
      centrex.afterLogin = LOGIN_PAGE;

      fetch.start(ACCOUNT);
      await settle();
      fetch.start(ACCOUNT);
      fetch.resume();
      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS * 5);

      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'rejected' });
      expect(centrex.ran).toHaveLength(1);
      expect(centrex.logged()).toContain('센트릭스가 로그인을 받지 않음');
    });

    it('비밀번호가 바뀌어 다시 오면 로그인해 둔 것을 지우고 다시 로그인한다', async () => {
      centrex.afterLogin = LOGIN_PAGE;
      fetch.start(ACCOUNT);
      await settle();
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, listPage());

      fetch.start({ ...ACCOUNT, password: 'pw-5678' });
      await settle();

      expect(centrex.forgotten).toBe(1);
      expect(centrex.ran).toHaveLength(2);
      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
    });

    it('로그인 화면이 알던 모양이 아니면 읽지 못한 것으로 알리고, 화면의 뼈대를 숫자를 가려 남긴다', async () => {
      centrex.opens.set(CENTREX_LOGIN_URL, {
        url: CENTREX_LOGIN_URL,
        html: '<body><form name="adminlogin"><p>점검 중 02-1234-5678</p></form></body>',
      });
      centrex.filled = false;

      fetch.start(ACCOUNT);
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'unreadable' });
      expect(centrex.logged()).toContain('센트릭스 로그인 화면이 알던 모양이 아님');
      expect(centrex.logged()).toContain('##-####-####');
      expect(centrex.logged()).not.toContain('1234');
    });

    it('센트릭스에 닿지 못하면 그렇다고 알리고, 조금 뒤에 스스로 다시 해 본다', async () => {
      centrex.opens.set(CENTREX_LOGIN_URL, new Error('net::ERR_INTERNET_DISCONNECTED'));

      fetch.start(ACCOUNT);
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'unreachable' });
      expect(centrex.logged()).toContain('센트릭스에 닿지 못함 net::ERR_INTERNET_DISCONNECTED');

      centrex.opens.set(CENTREX_LOGIN_URL, LOGIN_PAGE);
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, listPage());
      await vi.advanceTimersByTimeAsync(UNREACHABLE_RETRY_MS[0]);

      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
    });

    it('닿지 못한 것은 사람이 눌러 바로 다시 해 볼 수 있다', async () => {
      centrex.opens.set(CENTREX_LOGIN_URL, new Error('net::ERR_NAME_NOT_RESOLVED'));
      fetch.start(ACCOUNT);
      await settle();
      centrex.opens.set(CENTREX_LOGIN_URL, LOGIN_PAGE);
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, listPage());

      fetch.resume();
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
    });

    it('내선이 숫자가 아니면 녹취 목록을 묻지 못한다', async () => {
      centrex.afterLogin = MAIN_PAGE;

      fetch.start({ ...ACCOUNT, exten: '101a3321' });
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'unreadable' });
      expect(centrex.logged()).toContain('내선이 숫자가 아니라 녹취 목록을 묻지 못함');
    });

    it('로그인했는데도 목록 대신 로그인 화면이 나오면 되풀이하지 않고 읽지 못한 것으로 알린다', async () => {
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, LOGIN_PAGE);

      fetch.start(ACCOUNT);
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'unreadable' });
      expect(centrex.ran).toHaveLength(1);
    });
  });
});
