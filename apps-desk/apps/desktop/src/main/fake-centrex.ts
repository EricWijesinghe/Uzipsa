import { CENTREX_CAPTCHA_URL, CENTREX_LOGIN_URL } from './centrex-pages';

import type { RecordingFetchState } from '../shared/recording-fetch';
import type { CentrexPageView } from './centrex-pages';
import type { CentrexBrowser, RecordingFiles } from './recording-fetch-types';

const BASE = 'https://centrex.uplus.co.kr/premium';

export const LIST_URL = `${BASE}/backoffice/popup_record_list.html?naesun=3321&num_per_page=100`;
export const ACCOUNT = { id: '07012340001', password: 'pw-1234', exten: '3321' };
export const FILE = '3321-01012345678_20261113133731_mix.wav';
export const OTHER_FILE = '3321-0212345678_20261113140102_mix.wav';

export const LOGIN_PAGE: CentrexPageView = {
  url: CENTREX_LOGIN_URL,
  html: '<form name="adminlogin"><input id="id"><input id="pass"></form>',
};
export const CAPTCHA_PAGE: CentrexPageView = {
  url: CENTREX_CAPTCHA_URL,
  html: '<img src="captcha.php">',
};
export const MAIN_PAGE: CentrexPageView = {
  url: `${BASE}/backoffice/main.su.html`,
  html: '<frameset>',
};

export function downloadUrlOf(fileName: string): string {
  return `${BASE}/PHP/recorddownload.html?filename=${fileName}&prefix=&naesun=3321&proxyip=`;
}

export function listPage(...fileNames: string[]): CentrexPageView {
  const rows = fileNames.map((name) => `<tr><td>김상담</td><td>${name}</td></tr>`);
  return { url: LIST_URL, html: `<table>${rows.join('')}</table>` };
}

// 테스트에서 센트릭스 웹 관리 화면을 여는 창과 녹취 폴더를 흉내 낸다.
// 주소마다 열릴 화면을 정해 두고, 로그인 스크립트를 돌리면 옮겨 갈 화면을 정해 둔다. 무엇을 불렀는지는 적어 둔다.
export class FakeCentrex {
  readonly opens = new Map<string, CentrexPageView | Error>([[CENTREX_LOGIN_URL, LOGIN_PAGE]]);
  current: CentrexPageView = { url: 'about:blank', html: '' };
  // 로그인 스크립트를 돌리면 옮겨 갈 화면. null 이면 그 자리에 있는다.
  afterLogin: CentrexPageView | null = null;
  // 스크립트가 돌려주는 값. 거짓이면 알던 로그인 화면이 아니라는 뜻이다.
  filled = true;
  // 다음에 스크립트를 돌릴 때 한 번 부른다.
  onNextRun: (() => void) | null = null;
  readonly opened: string[] = [];
  readonly ran: string[] = [];
  readonly downloaded: (readonly [url: string, file: string])[] = [];
  shown = 0;
  hidden = 0;
  forgotten = 0;
  readonly saved = new Set<string>();
  readonly states: RecordingFetchState[] = [];
  readonly logs: string[] = [];
  private moved: () => void = () => undefined;

  readonly browser: CentrexBrowser = {
    open: async (url) => {
      this.opened.push(url);
      const next = this.opens.get(url);
      if (next instanceof Error) {
        throw next;
      }
      this.current = next ?? { url, html: '' };
      return Promise.resolve();
    },
    run: async (script) => {
      this.ran.push(script);
      const once = this.onNextRun;
      this.onNextRun = null;
      if (once !== null) {
        once();
      } else if (this.afterLogin !== null) {
        this.current = this.afterLogin;
      }
      return Promise.resolve(this.filled);
    },
    page: async () => Promise.resolve(this.current),
    download: async (url, file) => {
      this.downloaded.push([url, file]);
      return Promise.resolve();
    },
    show: () => {
      this.shown += 1;
    },
    hide: () => {
      this.hidden += 1;
    },
    onMoved: (listener) => {
      this.moved = listener;
    },
    forget: () => {
      this.forgotten += 1;
    },
  };

  readonly files: RecordingFiles = {
    has: (fileName) => this.saved.has(fileName),
    incoming: (fileName) => `${fileName}.part`,
    accept: (fileName) => {
      this.saved.add(fileName);
      return { saved: true };
    },
  };

  // 사람이 인증 창에서 보안문자를 넣어 화면이 넘어갔다.
  human(page: CentrexPageView): void {
    this.current = page;
    this.moved();
  }

  logged(): string {
    return this.logs.join('\n');
  }
}
