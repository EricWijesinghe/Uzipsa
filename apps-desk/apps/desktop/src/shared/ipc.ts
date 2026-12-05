// main 과 preload 가 같은 상수를 쓴다 — 채널 이름이 한 글자라도 어긋나면 응답이 영영 오지 않는다.
export const IPC_CHANNEL = {
  appVersion: 'app:version',
  windowTheme: 'window:theme',
  language: 'app:language',
  windowMode: 'window:mode',
  connectionStatus: 'connection:status',
  refreshTokenLoad: 'refresh-token:load',
  refreshTokenSave: 'refresh-token:save',
  refreshTokenClear: 'refresh-token:clear',
  autoStartGet: 'auto-start:get',
  autoStartSet: 'auto-start:set',
  // 상담 창 → main: 알림창에 보일 카드. main → 상담 창: 알림창에서 한 일.
  popupFeed: 'popup:feed',
  popupAction: 'popup:action',
  // main ↔ 알림창.
  popupState: 'popup:state',
  popupGetState: 'popup:get-state',
  popupOpen: 'popup:open',
  popupDismiss: 'popup:dismiss',
  popupRetry: 'popup:retry',
  popupResize: 'popup:resize',
  popupHover: 'popup:hover',
  // 상담 창 → main: 키폰 보조 프로그램을 띄워라 · 꺼라 · 이것을 시켜라. main → 상담 창: 보조 프로그램이 알린 것.
  keyphoneStart: 'keyphone:start',
  keyphoneStop: 'keyphone:stop',
  keyphoneSend: 'keyphone:send',
  keyphoneEvent: 'keyphone:event',
  // 녹취: 이 PC 의 녹취 폴더와 그 안의 녹음 파일.
  recordingFolderGet: 'recording:folder-get',
  recordingFolderChoose: 'recording:folder-choose',
  recordingFolderOpen: 'recording:folder-open',
  recordingHas: 'recording:has',
  recordingLocate: 'recording:locate',
  recordingRead: 'recording:read',
  // 녹음 파일 받기: 상태 묻기 · 상태가 바뀌면 알림 · 인증 창을 다시 보이거나 다시 해 보기.
  recordingFetchGet: 'recording-fetch:get',
  recordingFetchState: 'recording-fetch:state',
  recordingFetchResume: 'recording-fetch:resume',
  // 연결 기록: 한 줄 남기기 · 기록 폴더를 탐색기로 열기.
  logWrite: 'log:write',
  logFolderOpen: 'log:folder-open',
  // 자동 업데이트: 상태 묻기 · 상태가 바뀌면 알림 · 받아 둔 새 버전을 깔고 다시 시작.
  updateGet: 'update:get',
  updateState: 'update:state',
  updateInstall: 'update:install',
} as const;

// 알림창을 띄울 때 넘기는 실행 인자. preload 는 창이 둘이어도 파일이 하나라서(샌드박스 안에서는 다른 파일을
// 불러올 수 없다) 이것으로 어느 창인지 알아본다.
export const POPUP_WINDOW_ARGUMENT = '--uzipsa-desk-popup-window';
