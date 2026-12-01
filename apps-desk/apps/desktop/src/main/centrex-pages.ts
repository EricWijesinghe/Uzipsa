import { isRecordingFileName, parseRecordingName } from '../shared/recordings';

// 센트릭스 웹 관리 화면(LG U+)에 기대는 것을 여기에 모은다: 주소, 화면을 알아보는 법, 화면에서 값을 찾는 법.
// LG U+ 가 화면을 바꾸면 이 파일만 고친다.
// 로그인 페이지 말고는 실제 화면을 보지 못한 채, 지금 쓰는 다른 프로그램이 여는 주소를 따라 적었다.
// 그래서 값을 찾는 법은 여러 모양을 받게 넉넉히 두고, 처음 읽은 화면의 뼈대를 연결 기록에 남겨 맞춰 볼 수 있게 한다.

const ORIGIN = 'https://centrex.uplus.co.kr';
const BASE = `${ORIGIN}/premium`;

export const CENTREX_LOGIN_URL = `${BASE}/`;
export const CENTREX_CAPTCHA_URL = `${BASE}/backoffice/user070_captcha_auth.html?act=main`;

// 인증 창이 머물러도 되는 곳. 다른 곳으로는 옮겨 가지 못하게 한다.
export function isCentrexUrl(url: string): boolean {
  return URL.parse(url)?.origin === ORIGIN;
}

const NAESUN_LENGTH = 4;

// 내선의 녹취 목록. 내선은 숫자여야 한다.
export function centrexRecordListUrl(exten: string): string | null {
  if (!/^\d{1,8}$/u.test(exten)) {
    return null;
  }
  const naesun = exten.padStart(NAESUN_LENGTH, '0');
  return `${BASE}/backoffice/popup_record_list.html?naesun=${naesun}&num_per_page=100`;
}

// 로그인 칸을 채우고 페이지의 로그인 함수를 부른다. 페이지가 하는 일을 따로 베끼지 않는다.
// 칸이나 함수가 없으면(알던 로그인 화면이 아니면) 아무것도 하지 않고 거짓을 돌려준다.
export function centrexLoginScript(id: string, password: string): string {
  return `(() => {
  const id = document.getElementById('id');
  const pass = document.getElementById('pass');
  if (!(id instanceof HTMLInputElement) || !(pass instanceof HTMLInputElement)) { return false; }
  if (typeof on_login !== 'function') { return false; }
  id.value = ${JSON.stringify(id)};
  pass.value = ${JSON.stringify(password)};
  on_login();
  return true;
})()`;
}

export interface CentrexPageView {
  readonly url: string;
  readonly html: string;
}

// login 은 로그인하지 않은 채의 화면, captcha 는 보안문자를 넣으라는 화면, inside 는 그 밖(들어와 있다)이다.
export type CentrexPage = 'login' | 'captcha' | 'inside';

const LOGIN_PATHS = new Set(['/premium/', '/premium/index.html', '/premium/index.php']);

export function centrexPageOf(page: CentrexPageView): CentrexPage {
  if (/user070_captcha_auth/iu.test(page.url)) {
    return 'captcha';
  }
  const path = URL.parse(page.url)?.pathname ?? '';
  if (
    /name=["']?adminlogin\b/iu.test(page.html) ||
    LOGIN_PATHS.has(path) ||
    path.endsWith('/web_login.php')
  ) {
    return 'login';
  }
  // 주소는 그대로인데 내용만 보안문자 화면인 때. 메뉴의 글자에 걸리지 않게 그림이나 폼에 적힌 것만 본다.
  return /<(?:img|form)[^>]+captcha/iu.test(page.html) ? 'captcha' : 'inside';
}

export interface RecordFile {
  readonly fileName: string;
  // 그 파일을 받는 주소.
  readonly url: string;
}

const FILE_NAMES = /[^\s"'<>&?=,();\\/]+_\d{14}_mix\.(?:wav|mp3)/giu;
const DOWNLOAD_LINKS = /[^\s"'<>()]*recorddownload\.html\?[^\s"'<>]+/giu;

function decodeEntities(html: string): string {
  return html.replaceAll('&amp;', '&').replaceAll('&#38;', '&');
}

// 화면 어딘가에 적힌 값을 찾는다: 주소의 `이름=값`, 숨은 칸의 name · value, 스크립트의 `이름 = '값'`.
function valueOf(html: string, name: string): string {
  const patterns = [
    new RegExp(`[?&]${name}=([^&"'\\s<>]*)`, 'iu'),
    new RegExp(`name=["']?${name}["']?[^>]*?value=["']?([^"'\\s>]*)`, 'iu'),
    new RegExp(`value=["']?([^"'\\s>]*)["']?[^>]*?name=["']?${name}["']?[\\s/>]`, 'iu'),
    new RegExp(`\\b${name}["']?\\s*[:=]\\s*["']([^"']*)["']`, 'iu'),
  ];
  for (const pattern of patterns) {
    const match = pattern.exec(html);
    if (match?.[1] !== undefined) {
      return match[1];
    }
  }
  return '';
}

// 화면에 받는 주소가 통째로 적혀 있으면 그것을 쓴다.
function linkedFiles(html: string, pageUrl: string): Map<string, string> {
  const links = new Map<string, string>();
  for (const [link] of html.matchAll(DOWNLOAD_LINKS)) {
    const url = URL.parse(link, pageUrl);
    const fileName = url?.searchParams.get('filename') ?? null;
    if (url !== null && fileName !== null && !links.has(fileName)) {
      links.set(fileName, url.href);
    }
  }
  return links;
}

// 녹취 목록 화면에서 녹음 파일과 받는 주소를 읽는다. 센트릭스가 붙인 이름이 아닌 것과 센트릭스 밖의 주소는 버린다.
export function readRecordList(page: CentrexPageView, exten: string): readonly RecordFile[] {
  const html = decodeEntities(page.html);
  const links = linkedFiles(html, page.url);
  const naesun = exten.padStart(NAESUN_LENGTH, '0');
  const prefix = encodeURIComponent(valueOf(html, 'prefix'));
  const proxyip = encodeURIComponent(valueOf(html, 'proxyip'));
  const files = new Map<string, string>();
  for (const [fileName] of html.matchAll(FILE_NAMES)) {
    if (
      files.has(fileName) ||
      !isRecordingFileName(fileName) ||
      parseRecordingName(fileName) === null
    ) {
      continue;
    }
    const built = `${BASE}/PHP/recorddownload.html?filename=${encodeURIComponent(fileName)}&prefix=${prefix}&naesun=${naesun}&proxyip=${proxyip}`;
    const url = links.get(fileName) ?? built;
    if (isCentrexUrl(url)) {
      files.set(fileName, url);
    }
  }
  return [...files].map(([fileName, url]) => ({ fileName, url }));
}

const SHAPE_BEFORE = 260;
const SHAPE_LENGTH = 420;
const CONTROLS = /<(?:form|img|input|button|select|textarea)\b[^>]*>|<a\b[^>]*\bonclick=[^>]*>/giu;
const FUNCTIONS = /\bfunction\s+([A-Za-z_$][\w$]*)/gu;
const CONTROLS_LINE_LENGTH = 440;
const CONTROLS_LINES = 3;

// 숫자(전화번호 · 때)와 한글(이름)을 가린다.
function masked(text: string): string {
  return text
    .replace(/\s+/gu, ' ')
    .replace(/\d/gu, '#')
    .replace(/[ㄱ-ㆎ가-힣]+/gu, '가');
}

// 화면의 뼈대. 숫자(전화번호 · 때)와 한글(이름)을 가려 연결 기록에 남겨도 되게 한다.
// 첫 녹음 파일이 적힌 언저리를 잘라 낸다. 파일이 없으면 본문의 앞머리다.
export function centrexPageShape(html: string): string {
  const file = html.search(/_mix\.(?:wav|mp3)/iu);
  const body = html.search(/<body/iu);
  const from = file === -1 ? Math.max(0, body) : Math.max(0, file - SHAPE_BEFORE);
  return masked(html.slice(from, from + SHAPE_LENGTH));
}

// 화면에서 사람이 만지는 것(폼 · 그림 · 칸 · 단추)과 스크립트의 함수 이름만 추린다. 숫자와 한글은 가린다.
// 보안문자 화면처럼 본 적 없는 화면에 무엇이 놓여 있는지를 연결 기록으로 알아보는 데 쓴다. 길면 몇 줄로 나눈다.
export function centrexControlsShape(html: string): readonly string[] {
  const controls = Array.from(html.matchAll(CONTROLS), ([tag]) => masked(tag));
  const functions = Array.from(html.matchAll(FUNCTIONS), ([, name = '']) => name);
  const text = [...controls, functions.length === 0 ? '' : `함수 ${functions.join(' ')}`]
    .filter((part) => part !== '')
    .join(' ');
  return Array.from({ length: CONTROLS_LINES }, (_, index) =>
    text.slice(index * CONTROLS_LINE_LENGTH, (index + 1) * CONTROLS_LINE_LENGTH),
  ).filter((line) => line !== '');
}
