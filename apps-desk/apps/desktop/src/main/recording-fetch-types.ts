import type { RecordingFetchState } from '../shared/recording-fetch';
import type { CentrexPageView } from './centrex-pages';
import type { Accepted } from './recordings';

// 센트릭스 웹 관리 화면에 로그인할 것. 비밀번호는 서버가 내려 준 것을 들고만 있고 어디에도 적어 두지 않는다.
export interface CentrexAccount {
  readonly id: string;
  readonly password: string;
  // 내 키폰의 내선. 녹취 목록을 이것으로 묻는다.
  readonly exten: string;
}

// 센트릭스 웹 관리 화면을 여는 창. 실제 페이지를 열고, 그 안에서 스크립트를 돌리고, 파일을 받는다.
export interface CentrexBrowser {
  // 그 주소를 연다. 화면이 다 뜨고 더 옮겨 가지 않을 때까지 기다린다. 닿지 못하면 던진다.
  readonly open: (url: string) => Promise<void>;
  // 지금 화면에서 스크립트를 돌린다. 그 바람에 화면이 바뀌면 다 뜰 때까지 기다린다. 스크립트가 돌려준 값.
  readonly run: (script: string) => Promise<unknown>;
  readonly page: () => Promise<CentrexPageView>;
  // 그 주소의 파일을 받아 그 자리에 둔다. 못 받으면 던진다.
  readonly download: (url: string, file: string) => Promise<void>;
  readonly show: () => void;
  readonly hide: () => void;
  // 사람이 창 안에서 화면을 넘겼다(보안문자를 넣었다).
  readonly onMoved: (listener: () => void) => void;
  // 창을 닫고 로그인해 둔 것을 지운다.
  readonly forget: () => void;
}

export interface RecordingFiles {
  readonly has: (fileName: string) => boolean;
  readonly incoming: (fileName: string) => string | null;
  readonly accept: (fileName: string) => Accepted;
}

export interface RecordingFetchOptions {
  readonly browser: CentrexBrowser;
  readonly files: RecordingFiles;
  readonly onState: (state: RecordingFetchState) => void;
  readonly log: (text: string) => void;
}

export interface RecordingFetch {
  // 이 번호로 받기 시작한다. 같은 번호 · 같은 비밀번호로 이미 하고 있으면 그대로 둔다.
  readonly start: (account: CentrexAccount) => void;
  readonly stop: () => void;
  readonly getState: () => RecordingFetchState;
  // 사람이 눌렀다: 보안문자를 넣어야 하면 인증 창을 보이고, 받지 못하고 있으면 처음부터 다시 해 본다.
  readonly resume: () => void;
  // 통화가 끝났다. 센트릭스가 파일을 만들 틈을 주고 받아 본다.
  readonly fetchSoon: () => void;
}
