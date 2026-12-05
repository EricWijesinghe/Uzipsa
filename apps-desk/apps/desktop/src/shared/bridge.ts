import type { KeyphoneCommand, KeyphoneEvent } from './keyphone';
import type { LogEntry } from './log';
import type { PopupAction, PopupFeed } from './popup';
import type { RecordingFetchState } from './recording-fetch';
import type { RecordingQuery } from './recordings';
import type { UpdateState } from './update';
import type { Lang } from '@desk/ui/i18n';

// 화면의 테마. 밝은 테마 하나뿐이다(흰 화면만).
export type WindowTheme = 'light';

export function isWindowTheme(value: unknown): value is WindowTheme {
  return value === 'light';
}

// 서버와의 실시간 연결 상태. idle 은 아직 붙지 않은 것이다(로그인 전).
export const CONNECTION_STATUSES = ['idle', 'online', 'reconnecting', 'offline'] as const;
export type ConnectionStatus = (typeof CONNECTION_STATUSES)[number];

export function isConnectionStatus(value: unknown): value is ConnectionStatus {
  return CONNECTION_STATUSES.some((status) => status === value);
}

// 상태 표시줄 · 설정 화면 · 알림 영역 아이콘이 같은 말을 쓴다. idle 은 보일 말이 없다.
export const CONNECTION_LABELS: Readonly<Record<ConnectionStatus, string | null>> = {
  idle: null,
  online: '연결됨',
  reconnecting: '다시 연결하는 중',
  offline: '연결 끊김',
};

// 로그인 창(작고 크기가 고정된 창)과 상담 창. 같은 창이 모양만 바꾼다.
export type WindowMode = 'login' | 'main';

export function isWindowMode(value: unknown): value is WindowMode {
  return value === 'login' || value === 'main';
}

export interface AutoStartState {
  // 설치본에서만 바꿀 수 있다. 개발 중에는 false 다 — 개발용 실행 파일이 시작 프로그램에 올라가면 안 된다.
  readonly available: boolean;
  readonly enabled: boolean;
}

// 화면이 window.desktop 으로 쓸 수 있는 것 전부다.
// 화면은 electron 과 node 를 직접 부르지 못하고, preload 가 여기 적힌 것만 열어 준다.
export interface DesktopBridge {
  // 'win32' · 'darwin' 등. 창 단추가 놓이는 자리가 운영체제마다 달라서 화면이 알아야 한다.
  readonly platform: string;
  readonly getAppVersion: () => Promise<string>;
  // Windows 가 그리는 최소화 · 최대화 · 닫기 단추의 색을 화면 테마에 맞춘다.
  readonly setWindowTheme: (theme: WindowTheme) => void;
  // 화면이 고른 언어(한국어 · 영어). 알림 영역 메뉴 같은 main 의 글도 그 말로 적는다.
  readonly setLanguage: (lang: Lang) => void;
  // 창을 로그인 창이나 상담 창 모양으로 바꾼다. 창은 화면이 처음 이것을 부를 때 보인다 —
  // 어느 모양으로 뜰지 정해지기 전에 보이면 크기가 바뀌는 것이 눈에 띈다.
  readonly setWindowMode: (mode: WindowMode) => void;
  // 알림 영역 아이콘에 연결 상태를 보인다.
  readonly setConnectionStatus: (status: ConnectionStatus) => void;
  // 갱신 토큰은 운영체제의 보안 저장소로 암호화해 사용자 폴더에 둔다. 암호화할 수 없는 환경에서는 저장하지 않는다.
  readonly loadRefreshToken: () => Promise<string | null>;
  readonly saveRefreshToken: (refreshToken: string) => Promise<void>;
  readonly clearRefreshToken: () => Promise<void>;
  // Windows 를 켤 때 자동 실행.
  readonly getAutoStart: () => Promise<AutoStartState>;
  readonly setAutoStart: (enabled: boolean) => Promise<AutoStartState>;
  // 울림 알림창(화면 오른쪽 아래의 작은 창)에 보일 카드를 넘긴다.
  readonly showPopups: (feed: PopupFeed) => void;
  // 알림창에서 한 일(카드를 눌렀다 · 닫았다 · 다시 연결을 눌렀다)을 듣는다. 돌려주는 함수를 부르면 그만 듣는다.
  readonly onPopupAction: (listener: (action: PopupAction) => void) => () => void;
  // 키폰 보조 프로그램(내 키폰에 붙는 작은 프로그램)을 띄우고 끈다. 띄울 때마다 새로 뜬다.
  readonly startKeyphone: () => void;
  readonly stopKeyphone: () => void;
  readonly sendKeyphone: (command: KeyphoneCommand) => void;
  // 보조 프로그램이 알린 것(떴다 · 로그인됐다 · 받았다 · 끝났다 · 끊겼다)을 듣는다. 돌려주는 함수를 부르면 그만 듣는다.
  readonly onKeyphoneEvent: (listener: (event: KeyphoneEvent) => void) => () => void;
  // 녹취 폴더. 녹음 파일은 이 PC 에만 둔다.
  readonly getRecordingFolder: () => Promise<string>;
  // 폴더를 고르는 창을 띄운다. 고르지 않고 닫으면 쓰던 폴더를 돌려준다.
  readonly chooseRecordingFolder: () => Promise<string>;
  // 탐색기로 녹취 폴더를 연다. 파일 이름을 주면 그 파일이 있는 자리를 보인다.
  readonly openRecordingFolder: (fileName?: string) => void;
  // 그 이름의 녹음 파일이 이 PC 에 있는가.
  readonly hasRecording: (fileName: string) => Promise<boolean>;
  // 방금 끝난 통화의 녹음 파일 이름. 아직 없으면 null.
  readonly locateRecording: (query: RecordingQuery) => Promise<string | null>;
  // 녹음 파일의 내용. 이 PC 에 없으면 null.
  readonly readRecording: (fileName: string) => Promise<Uint8Array | null>;
  // 센트릭스에 쌓인 녹음 파일을 이 PC 로 받는 일의 상태.
  readonly getRecordingFetch: () => Promise<RecordingFetchState>;
  readonly onRecordingFetch: (listener: (state: RecordingFetchState) => void) => () => void;
  // 보안문자를 넣어야 하면 인증 창을 보이고, 받지 못하고 있으면 다시 해 본다.
  readonly resumeRecordingFetch: () => void;
  // 연결 기록(서버 · 키폰과 붙지 못한 까닭)에 한 줄 남긴다. 파일은 이 PC 에만 있다.
  readonly writeLog: (entry: LogEntry) => void;
  // 탐색기로 연결 기록 폴더를 연다.
  readonly openLogFolder: () => void;
  // 자동 업데이트. 새 버전을 받는 중인지, 다 받아 다시 시작만 남았는지.
  readonly getUpdateState: () => Promise<UpdateState>;
  readonly onUpdateState: (listener: (state: UpdateState) => void) => () => void;
  // 받아 둔 새 버전을 깔고 프로그램을 다시 띄운다.
  readonly installUpdate: () => void;
}
