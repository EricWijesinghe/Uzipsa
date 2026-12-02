// 서버 주소는 빌드할 때 VITE_API_BASE_URL 로 넣는다. 넣지 않으면 개발용 주소(이 PC 의 8080)다.
export const DEVELOPMENT_SERVER = 'http://localhost:8080';

export function serverAddress(configured: unknown): string {
  return typeof configured === 'string' && configured.trim() !== ''
    ? configured.trim()
    : DEVELOPMENT_SERVER;
}

// 화면이 닿아도 되는 곳: 서버의 REST 주소와, 같은 서버의 실시간 연결(WebSocket) 주소.
export function connectSources(baseUrl: string): readonly string[] {
  const url = new URL(baseUrl);
  const socketProtocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
  return [url.origin, `${socketProtocol}//${url.host}`];
}

// 화면의 콘텐츠 보안 정책. 우리 묶음의 스크립트 · 스타일 · 글꼴만 쓰고, 서버 말고는 어디에도 연결하지 않는다.
// 스타일은 요소의 style 속성까지만 푼다(칸 너비 · 떠 있는 것의 자리를 속성으로 넣는다).
export function contentSecurityPolicy(baseUrl: string): string {
  return [
    "default-src 'none'",
    "script-src 'self'",
    "style-src 'self'",
    "style-src-attr 'unsafe-inline'",
    "img-src 'self' data:",
    "font-src 'self'",
    // 녹취는 이 PC 의 파일을 읽어 화면 안에서 만든 주소(blob)로 튼다.
    'media-src blob:',
    `connect-src ${connectSources(baseUrl).join(' ')}`,
    "base-uri 'none'",
    "form-action 'none'",
  ].join('; ');
}
