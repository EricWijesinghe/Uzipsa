// `import file from './x.png?asset'` — 빌드가 파일을 결과물 폴더로 옮기고 그 경로를 돌려준다.
/// <reference types="electron-vite/node" />

// 빌드할 때 넣는 값(electron-vite 가 main 에도 VITE_ 로 시작하는 환경변수를 넣는다).
interface ImportMetaEnv {
  // 우집사 서버 주소. 없으면 개발용 주소다.
  // eslint-disable-next-line @typescript-eslint/naming-convention -- 빌드 환경변수의 이름 그대로다
  readonly VITE_API_BASE_URL?: string;
  // 업데이트 서명의 공개 키(Ed25519 SPKI, base64). 없으면(CI 의 개발용 빌드) 새 버전을 찾지 않는다.
  // eslint-disable-next-line @typescript-eslint/naming-convention -- 빌드 환경변수의 이름 그대로다
  readonly VITE_DESK_UPDATE_PUBLIC_KEY?: string;
}
