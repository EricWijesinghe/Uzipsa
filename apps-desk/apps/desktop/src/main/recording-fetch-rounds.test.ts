import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import {
  ACCOUNT,
  CAPTCHA_PAGE,
  FakeCentrex,
  FILE,
  LIST_URL,
  listPage,
  LOGIN_PAGE,
  MAIN_PAGE,
  OTHER_FILE,
} from './fake-centrex';
import {
  AFTER_CALL_MS,
  createRecordingFetch,
  FETCH_EVERY_MS,
  ROUND_FAILURES_TO_TELL,
} from './recording-fetch';

import type { RecordingFetch } from './recording-fetch-types';

describe('녹음 파일 받기 — 받고 있는 동안', () => {
  let centrex: FakeCentrex;
  let fetch: RecordingFetch;

  // 걸어 둔 일이 다 끝나게 한다.
  async function settle(): Promise<void> {
    await vi.advanceTimersByTimeAsync(0);
  }

  // 보안문자 없이 들어가 받고 있는 상태로 만든다.
  async function startReady(...fileNames: string[]): Promise<void> {
    centrex.afterLogin = MAIN_PAGE;
    centrex.opens.set(LIST_URL, listPage(...fileNames));
    fetch.start(ACCOUNT);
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

  describe('되풀이', () => {
    it('정해 둔 간격마다 목록을 다시 읽고 새로 생긴 파일만 받는다', async () => {
      await startReady(FILE);
      centrex.opens.set(LIST_URL, listPage(FILE, OTHER_FILE));

      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS);

      expect(centrex.downloaded.map(([, file]) => file)).toStrictEqual([
        `${FILE}.part`,
        `${OTHER_FILE}.part`,
      ]);
    });

    it('통화가 끝나면 조금 뒤와 그 조금 뒤에 받아 본다', async () => {
      await startReady();
      const opened = centrex.opened.length;

      fetch.fetchSoon();
      await vi.advanceTimersByTimeAsync(AFTER_CALL_MS[0] - 1);
      expect(centrex.opened).toHaveLength(opened);

      centrex.opens.set(LIST_URL, listPage(FILE));
      await vi.advanceTimersByTimeAsync(1);
      expect(centrex.saved.has(FILE)).toBe(true);

      await vi.advanceTimersByTimeAsync(AFTER_CALL_MS[1] - AFTER_CALL_MS[0]);
      expect(centrex.opened).toHaveLength(opened + 2);
    });

    it('로그인이 풀려 목록 대신 로그인 화면이 나오면 다시 로그인한다', async () => {
      await startReady();
      centrex.opens.set(LIST_URL, LOGIN_PAGE);
      centrex.onNextRun = () => {
        centrex.current = MAIN_PAGE;
        centrex.opens.set(LIST_URL, listPage(FILE));
      };

      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS);

      expect(centrex.logged()).toContain('센트릭스 로그인이 풀려 다시 로그인함');
      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
      expect(centrex.saved.has(FILE)).toBe(true);
    });

    it('도중에 보안문자를 다시 넣어야 하면 창을 스스로 띄우지 않는다. 사람이 누르면 띄운다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      centrex.opens.set(LIST_URL, listPage());
      fetch.start(ACCOUNT);
      await settle();
      centrex.human(MAIN_PAGE);
      await settle();
      expect(centrex.shown).toBe(1);
      centrex.opens.set(LIST_URL, CAPTCHA_PAGE);

      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS);

      expect(fetch.getState()).toStrictEqual({ phase: 'needsCaptcha' });
      expect(centrex.shown).toBe(1);

      fetch.resume();

      expect(centrex.shown).toBe(2);
    });

    it('목록을 한두 번 못 읽는 것은 알리지 않고 다음 차례에 다시 읽는다. 잇달아 못 읽으면 알린다', async () => {
      await startReady();
      centrex.opens.set(LIST_URL, new Error('net::ERR_TIMED_OUT'));

      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS * (ROUND_FAILURES_TO_TELL - 1));
      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });

      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS);
      expect(fetch.getState()).toStrictEqual({ phase: 'failed', reason: 'unreachable' });
    });
  });

  describe('연결 기록', () => {
    it('처음 읽은 목록의 뼈대를 한 번 남긴다. 숫자와 이름은 가리고, 그 뒤로는 받은 개수만 남긴다', async () => {
      await startReady(FILE);
      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS);

      expect(centrex.logs.map((text) => text.slice(0, 16))).toStrictEqual([
        '녹취 목록을 읽음 파일 1개 ',
        '녹음 파일 1개 받음',
      ]);
      expect(centrex.logged()).toContain(
        '<td>가</td><td>####-###########_##############_mix.wav</td>',
      );
      expect(centrex.logged()).not.toMatch(/01012345678|김상담|pw-1234|07012340001/u);
    });
  });

  describe('그만두기', () => {
    it('그만두면 창을 닫고 로그인해 둔 것을 지운다. 걸어 둔 차례도 돌지 않는다', async () => {
      await startReady();
      const opened = centrex.opened.length;

      fetch.stop();
      fetch.fetchSoon();
      await vi.advanceTimersByTimeAsync(FETCH_EVERY_MS * 2);

      expect(fetch.getState()).toStrictEqual({ phase: 'idle' });
      expect(centrex.forgotten).toBe(1);
      expect(centrex.opened).toHaveLength(opened);
    });

    it('로그인하는 도중에 그만두면 늦게 온 답을 버린다', async () => {
      centrex.afterLogin = CAPTCHA_PAGE;
      fetch.start(ACCOUNT);

      fetch.stop();
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'idle' });
      expect(centrex.shown).toBe(0);
    });

    it('앞선 일이 끝나기 전에 다른 번호로 다시 시작해도 새 번호로 로그인한다', async () => {
      centrex.afterLogin = MAIN_PAGE;
      centrex.opens.set(LIST_URL, listPage());
      fetch.start(ACCOUNT);

      fetch.start({ ...ACCOUNT, id: '07012340002' });
      await settle();

      expect(fetch.getState()).toStrictEqual({ phase: 'ready' });
      expect(centrex.ran.at(-1)).toContain('"07012340002"');
    });

    it('같은 번호 · 같은 비밀번호로 다시 시작하라고 하면 하던 것을 그대로 둔다', async () => {
      await startReady();
      const opened = centrex.opened.length;

      fetch.start({ ...ACCOUNT });
      await settle();

      expect(centrex.opened).toHaveLength(opened);
      expect(centrex.forgotten).toBe(0);
    });
  });
});
