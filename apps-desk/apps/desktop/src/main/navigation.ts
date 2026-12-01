// 창이 다른 주소로 옮겨 가도 되는지, 메시지를 보낸 화면이 우리 화면인지 본다. 앱 화면 자신만 허락한다.
// 개발 때는 개발 서버, 설치본에서는 앱 전용 주소(app://desk)다.
export function isAppNavigation(targetUrl: string, appUrl: string): boolean {
  const target = URL.parse(targetUrl);
  const app = URL.parse(appUrl);
  if (target === null || app === null) {
    return false;
  }
  if (target.protocol !== app.protocol) {
    return false;
  }
  // file: 주소는 호스트가 모두 비어 있다 — 호스트로 비교하면 디스크의 아무 파일이나 열린다.
  if (app.protocol === 'file:') {
    return target.pathname === app.pathname;
  }
  // 출처(origin)로 비교하지 않는다. 앱 전용 주소 같은 비표준 스킴은 출처가 모두 "null" 로 나와서 서로 같아 보인다.
  return target.host === app.host;
}
