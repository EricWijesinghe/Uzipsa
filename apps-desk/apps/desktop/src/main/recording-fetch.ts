import { NO_RECORDING_FETCH, sameRecordingFetchState } from '../shared/recording-fetch';

import {
  CENTREX_LOGIN_URL,
  centrexControlsShape,
  centrexLoginScript,
  centrexPageOf,
  centrexPageShape,
  centrexRecordListUrl,
  readRecordList,
} from './centrex-pages';
import { createRecordingReceiver } from './recording-receive';

import type { RecordingFetchFailure, RecordingFetchState } from '../shared/recording-fetch';
import type {
  CentrexAccount,
  RecordingFetch,
  RecordingFetchOptions,
} from './recording-fetch-types';

// 받을 것이 없어도 이 간격으로 목록을 읽는다. 로그인이 풀리지 않게 하는 구실도 한다.
export const FETCH_EVERY_MS = 3 * 60 * 1000;
// 통화가 끝난 뒤 받아 보는 때. 화면은 끝나고 10분 동안 녹음 파일을 찾는다.
export const AFTER_CALL_MS = [10_000, 40_000] as const;
// 센트릭스에 닿지 못했을 때 다시 해 보기까지 기다리는 시간. 마지막 값에서 머문다.
export const UNREACHABLE_RETRY_MS = [60_000, 120_000, 300_000, 600_000] as const;
// 받고 있던 중에 목록을 잇달아 이만큼 못 읽으면 받지 못하고 있다고 알린다. 한두 번의 끊김은 다음 차례가 메운다.
export const ROUND_FAILURES_TO_TELL = 3;

type Task = (mine: number) => Promise<void>;

function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

function sameAccount(one: CentrexAccount | null, other: CentrexAccount): boolean {
  return (
    one !== null &&
    one.id === other.id &&
    one.password === other.password &&
    one.exten === other.exten
  );
}

// 센트릭스에 쌓인 녹음 파일을 이 PC 의 녹취 폴더로 가져온다.
// 로그인 → (보안문자: 사람이 넣는다) → 녹취 목록 → 아직 없는 파일만 받기 → 되풀이.
export function createRecordingFetch(options: RecordingFetchOptions): RecordingFetch {
  const { browser, log } = options;
  const receiver = createRecordingReceiver(browser, options.files, log);
  let state: RecordingFetchState = NO_RECORDING_FETCH;
  let account: CentrexAccount | null = null;
  // 받기를 새로 시작하거나 그만둘 때마다 는다. 앞선 일이 늦게 돌려준 답을 버리는 데 쓴다.
  let run = 0;
  // 창으로 일을 하는 중이다. 창은 하나라 한 번에 한 가지만 한다. 그동안 들어온 일은 하나만 기다리게 둔다.
  let busy = false;
  let waiting: { readonly run: number; readonly task: Task } | null = null;
  let roundTimer: ReturnType<typeof setTimeout> | undefined;
  let retryTimer: ReturnType<typeof setTimeout> | undefined;
  const soonTimers = new Set<ReturnType<typeof setTimeout>>();
  let unreachableTries = 0;
  let roundFailures = 0;
  // 인증 창은 받기를 시작하고 처음 한 번만 스스로 띄운다. 일하는 중에 창이 불쑥 뜨지 않게, 그 뒤에는 사람이 눌러야 뜬다.
  let shownOnce = false;
  let shapeLogged = false;
  let captchaLogged = false;

  function set(next: RecordingFetchState): void {
    if (!sameRecordingFetchState(state, next)) {
      state = next;
      options.onState(next);
    }
  }

  function clearTimers(): void {
    clearTimeout(roundTimer);
    clearTimeout(retryTimer);
    for (const timer of soonTimers) {
      clearTimeout(timer);
    }
    soonTimers.clear();
  }

  function fail(reason: RecordingFetchFailure, text: string): void {
    log(text);
    browser.hide();
    set({ phase: 'failed', reason });
  }

  // 보안문자 화면이다. 본 적 없는 화면이라 무엇이 놓여 있는지를 처음 한 번 남긴다.
  function needCaptcha(html: string): void {
    if (!captchaLogged) {
      captchaLogged = true;
      for (const line of centrexControlsShape(html)) {
        log(`보안문자 화면 ${line}`);
      }
    }
    set({ phase: 'needsCaptcha' });
    if (!shownOnce) {
      shownOnce = true;
      browser.show();
    }
  }

  // 녹취 목록을 읽고 아직 없는 파일을 받는다. signedIn 은 방금 로그인했다는 뜻이다 —
  // 그런데도 로그인 화면이 나오면 다시 로그인하지 않는다(같은 일을 되풀이하게 된다).
  async function readList(mine: number, signedIn: boolean): Promise<void> {
    const current = account;
    const url = current === null ? null : centrexRecordListUrl(current.exten);
    if (current === null || url === null) {
      fail('unreadable', '내선이 숫자가 아니라 녹취 목록을 묻지 못함');
      return;
    }
    await browser.open(url);
    const page = await browser.page();
    if (run !== mine) {
      return;
    }
    const kind = centrexPageOf(page);
    if (kind === 'captcha') {
      needCaptcha(page.html);
    } else if (kind === 'inside') {
      const listed = readRecordList(page, current.exten);
      if (!shapeLogged) {
        shapeLogged = true;
        log(`녹취 목록을 읽음 파일 ${String(listed.length)}개 ${centrexPageShape(page.html)}`);
      }
      browser.hide();
      unreachableTries = 0;
      roundFailures = 0;
      set({ phase: 'ready' });
      await receiver.receiveAll(listed, () => run === mine);
    } else if (signedIn) {
      fail(
        'unreadable',
        `로그인했는데 녹취 목록 대신 로그인 화면이 나옴 ${centrexPageShape(page.html)}`,
      );
    } else {
      log('센트릭스 로그인이 풀려 다시 로그인함');
      await signIn(mine);
    }
  }

  // 로그인 칸을 채워 보낸다. 들어갔으면 그 뒤의 화면, 못 들어갔으면 null(까닭은 여기서 알린다).
  async function submitLogin(
    mine: number,
    current: CentrexAccount,
  ): Promise<'captcha' | 'inside' | null> {
    const filled = await browser.run(centrexLoginScript(current.id, current.password));
    const page = await browser.page();
    if (run !== mine) {
      return null;
    }
    if (filled !== true) {
      fail('unreadable', `센트릭스 로그인 화면이 알던 모양이 아님 ${centrexPageShape(page.html)}`);
      return null;
    }
    const kind = centrexPageOf(page);
    if (kind === 'login') {
      fail('rejected', '센트릭스가 로그인을 받지 않음');
      return null;
    }
    return kind;
  }

  async function signIn(mine: number): Promise<void> {
    const current = account;
    if (current === null) {
      return;
    }
    set({ phase: 'signingIn' });
    await browser.open(CENTREX_LOGIN_URL);
    const first = centrexPageOf(await browser.page());
    if (run !== mine) {
      return;
    }
    // 로그인해 둔 것이 살아 있으면 로그인 화면이 아닌 곳이 나온다.
    const kind = first === 'login' ? await submitLogin(mine, current) : first;
    if (kind === 'captcha') {
      needCaptcha((await browser.page()).html);
    } else if (kind === 'inside') {
      await readList(mine, true);
    }
  }

  // 사람이 인증 창에서 화면을 넘겼다. 보안문자 화면에 그대로면(틀리게 넣었으면) 둔다.
  async function afterHuman(mine: number): Promise<void> {
    const kind = centrexPageOf(await browser.page());
    if (run !== mine || kind === 'captcha') {
      return;
    }
    if (kind === 'login') {
      await signIn(mine);
    } else {
      await readList(mine, true);
    }
  }

  function retryLater(mine: number): void {
    const last = UNREACHABLE_RETRY_MS.length - 1;
    const delay = UNREACHABLE_RETRY_MS[Math.min(unreachableTries, last)] ?? FETCH_EVERY_MS;
    unreachableTries += 1;
    clearTimeout(retryTimer);
    retryTimer = setTimeout(() => {
      work(mine, signIn);
    }, delay);
  }

  // 화면을 열지 못했다. 로그인이 틀린 것이 아니라서 스스로 다시 해 본다.
  function unreachable(mine: number, error: unknown): void {
    const text = `센트릭스에 닿지 못함 ${messageOf(error)}`;
    roundFailures += 1;
    if (state.phase === 'ready' && roundFailures < ROUND_FAILURES_TO_TELL) {
      // 받고 있던 중의 한두 번은 알리지 않는다. 다음 차례에 다시 읽는다.
      log(text);
      return;
    }
    fail('unreachable', text);
    retryLater(mine);
  }

  function finished(mine: number): void {
    busy = false;
    const next = waiting;
    waiting = null;
    if (run === mine && state.phase === 'ready') {
      clearTimeout(roundTimer);
      roundTimer = setTimeout(() => {
        round(mine);
      }, FETCH_EVERY_MS);
    }
    if (next !== null) {
      work(next.run, next.task);
    }
  }

  // 창으로 하는 일은 한 번에 하나만 한다. 하는 중에 들어온 일은 끝난 뒤에 한다.
  function work(mine: number, task: Task): void {
    if (run !== mine) {
      return;
    }
    if (busy) {
      // 같은 차례의 일이 이미 기다리고 있으면 그것을 둔다(먼저 온 로그인이 목록 읽기까지 한다).
      if (waiting?.run !== mine) {
        waiting = { run: mine, task };
      }
      return;
    }
    busy = true;
    task(mine)
      .catch((error: unknown) => {
        if (run === mine) {
          unreachable(mine, error);
        }
      })
      .finally(() => {
        finished(mine);
      });
  }

  function round(mine: number): void {
    // 보안문자를 기다리는 동안에는 창을 건드리지 않는다 — 사람이 넣고 있는 화면이 넘어가 버린다.
    if (state.phase === 'ready') {
      work(mine, async (current) => readList(current, false));
    }
  }

  function begin(): void {
    run += 1;
    clearTimers();
    unreachableTries = 0;
    roundFailures = 0;
    shownOnce = false;
    shapeLogged = false;
    captchaLogged = false;
    receiver.reset();
    set({ phase: 'signingIn' });
    work(run, signIn);
  }

  browser.onMoved(() => {
    if (state.phase === 'needsCaptcha') {
      work(run, afterHuman);
    }
  });

  return {
    getState: () => state,
    start: (next) => {
      // 같은 값으로 이미 하고 있거나, 같은 값으로 거절됐다. 다시 해도 같다.
      if (sameAccount(account, next) && state.phase !== 'idle') {
        return;
      }
      if (account !== null) {
        // 다른 번호로 로그인해 둔 것을 지운다.
        browser.forget();
      }
      account = next;
      begin();
    },
    stop: () => {
      run += 1;
      clearTimers();
      account = null;
      browser.forget();
      set(NO_RECORDING_FETCH);
    },
    resume: () => {
      if (state.phase === 'needsCaptcha') {
        browser.show();
      } else if (state.phase === 'failed' && state.reason !== 'rejected' && account !== null) {
        // 로그인이 거절된 것은 다시 하지 않는다. 같은 값으로 잇달아 틀리면 번호가 잠길 수 있다.
        begin();
      }
    },
    fetchSoon: () => {
      const mine = run;
      for (const delay of AFTER_CALL_MS) {
        const timer = setTimeout(() => {
          soonTimers.delete(timer);
          round(mine);
        }, delay);
        soonTimers.add(timer);
      }
    },
  };
}
