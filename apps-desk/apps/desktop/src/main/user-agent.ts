// 서버로 보내는 요청마다 붙는 프로그램 표시(User-Agent)에 넣을 이름.
const PRODUCT = 'uzipsa-desk';

// 영문 · 숫자 · 기호가 아닌 글자가 낀 토막.
const UNSAFE_TOKEN = /\S*[^\x20-\x7E]\S*/g;

// Electron 은 프로그램 이름을 프로그램 표시에 그대로 넣는데, 설치본의 이름은 한글이다.
// 서버는 머리말에 한글이 든 요청을 그 머리말을 읽는 순간 400 으로 거절한다. 일반 요청에서는 이 머리말을 읽지 않아
// 지나가고, 머리말을 모두 읽는 실시간 연결(WebSocket)만 붙지 못한다. 이름 토막만 영문으로 바꾼다.
export function plainUserAgent(userAgent: string, version: string): string {
  return userAgent.replace(UNSAFE_TOKEN, () => `${PRODUCT}/${version}`);
}

// 남의 웹 페이지를 여는 창에 쓰는 프로그램 표시. 우리 이름과 Electron 토막을 뺀, 보통 브라우저의 모양이다 —
// 낯선 프로그램 표시를 받지 않는 페이지가 있다.
export function browserUserAgent(userAgent: string): string {
  return userAgent.replace(new RegExp(`\\s(?:${PRODUCT}|Electron)/\\S+`, 'gu'), '');
}
