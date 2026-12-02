import { resolve, sep } from 'node:path';

// 설치본의 화면은 파일 주소(file://)가 아니라 앱 전용 주소로 띄운다.
// 파일로 띄우면 화면의 출처가 요청 종류마다 달라져서(REST 는 출처 없음, WebSocket 은 file://)
// 서버의 허용 출처 하나로 맞출 수 없다. 전용 주소면 출처가 app://desk 하나다.
export const APP_SCHEME = 'app';
const APP_HOST = 'desk';
export const APP_URL = `${APP_SCHEME}://${APP_HOST}/index.html`;
// 울림 알림창의 화면. 상담 창 화면과 같은 폴더에 있다.
export const POPUP_PAGE = 'popup.html';

// 요청 주소를 화면 폴더 안의 파일 경로로 바꾼다. 우리 주소가 아니거나 화면 폴더 밖을 가리키면 null.
export function resolveAppFile(requestUrl: string, rendererDir: string): string | null {
  const url = URL.parse(requestUrl);
  if (url?.protocol !== `${APP_SCHEME}:` || url.host !== APP_HOST) {
    return null;
  }
  let pathname: string;
  try {
    pathname = decodeURIComponent(url.pathname);
  } catch {
    return null;
  }
  if (pathname.includes('\0')) {
    return null;
  }
  const root = resolve(rendererDir);
  const file = resolve(root, `.${pathname === '/' || pathname === '' ? '/index.html' : pathname}`);
  // 주소에 ../ 를 숨겨(%2e%2e 등) 화면 폴더 밖의 파일을 읽으려는 요청을 막는다.
  return file.startsWith(root + sep) ? file : null;
}
