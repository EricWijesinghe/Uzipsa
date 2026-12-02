import { describe, expect, it } from 'vitest';

import {
  CENTREX_CAPTCHA_URL,
  CENTREX_LOGIN_URL,
  centrexControlsShape,
  centrexLoginScript,
  centrexPageOf,
  centrexPageShape,
  centrexRecordListUrl,
  isCentrexUrl,
  readRecordList,
} from './centrex-pages';

const BASE = 'https://centrex.uplus.co.kr/premium';
const LIST_URL = `${BASE}/backoffice/popup_record_list.html?naesun=3321&num_per_page=100`;
const FIRST = '3321-01012345678_20261113133731_mix.wav';
const SECOND = '3321-0212345678_20261113140102_mix.mp3';

describe('센트릭스 웹 관리 화면', () => {
  describe('주소', () => {
    it('센트릭스 안의 주소만 받는다', () => {
      expect(isCentrexUrl(CENTREX_LOGIN_URL)).toBe(true);
      expect(isCentrexUrl(CENTREX_CAPTCHA_URL)).toBe(true);
      expect(isCentrexUrl('https://centrex.uplus.co.kr.example.test/premium/')).toBe(false);
      expect(isCentrexUrl('http://centrex.uplus.co.kr/premium/')).toBe(false);
      expect(isCentrexUrl('about:blank')).toBe(false);
      expect(isCentrexUrl('주소가 아님')).toBe(false);
    });

    it('녹취 목록은 내선 네 자리로 묻는다', () => {
      expect(centrexRecordListUrl('3321')).toBe(LIST_URL);
      expect(centrexRecordListUrl('21')).toBe(
        `${BASE}/backoffice/popup_record_list.html?naesun=0021&num_per_page=100`,
      );
    });

    it('내선이 숫자가 아니면 묻지 못한다', () => {
      expect(centrexRecordListUrl('101a3321')).toBeNull();
      expect(centrexRecordListUrl('')).toBeNull();
      expect(centrexRecordListUrl('3321&x=1')).toBeNull();
    });
  });

  describe('로그인 스크립트', () => {
    it('아이디 · 비밀번호를 글자 그대로 넣는다. 따옴표나 줄바꿈이 있어도 스크립트가 깨지지 않는다', () => {
      const script = centrexLoginScript('07012340001', `p'w"\\\n</script>`);

      expect(script).toContain('"07012340001"');
      expect(script).toContain(JSON.stringify(`p'w"\\\n</script>`));
      expect(script).toContain('on_login()');
      // 스스로 불리는 함수 하나로 감싸여 있다.
      expect(script.startsWith('(() => {')).toBe(true);
      expect(script.endsWith('})()')).toBe(true);
    });
  });

  describe('어느 화면인지', () => {
    it('보안문자 화면은 주소로 알아본다', () => {
      expect(centrexPageOf({ url: CENTREX_CAPTCHA_URL, html: '' })).toBe('captcha');
      expect(
        centrexPageOf({
          url: `${BASE}/backoffice/user070_captcha_auth.html?act=main.su`,
          html: '',
        }),
      ).toBe('captcha');
    });

    it('로그인 화면은 로그인 폼이나 주소로 알아본다', () => {
      const form = '<form name="adminlogin" method="post"><input id="id"></form>';
      expect(centrexPageOf({ url: `${BASE}/backoffice/main.su.html`, html: form })).toBe('login');
      expect(centrexPageOf({ url: CENTREX_LOGIN_URL, html: '' })).toBe('login');
      expect(centrexPageOf({ url: `${BASE}/PHP/web_login.php`, html: '<script></script>' })).toBe(
        'login',
      );
    });

    it('주소는 그대로인데 보안문자 그림이 있는 화면도 보안문자 화면이다', () => {
      expect(
        centrexPageOf({ url: LIST_URL, html: '<img src="captcha_image.php"><input name="code">' }),
      ).toBe('captcha');
    });

    it('그 밖은 들어와 있는 화면이다. 메뉴에 보안문자라는 글자가 있어도 그렇다', () => {
      expect(centrexPageOf({ url: `${BASE}/backoffice/main.su.html`, html: '<a>메뉴</a>' })).toBe(
        'inside',
      );
      expect(
        centrexPageOf({ url: LIST_URL, html: '<a href="user_captcha.html">captcha</a>' }),
      ).toBe('inside');
    });
  });

  describe('녹취 목록 읽기', () => {
    it('받는 주소가 통째로 적혀 있으면 그것을 쓴다', () => {
      const html = `<a href="../PHP/recorddownload.html?filename=${FIRST}&amp;prefix=20261113&amp;naesun=3321&amp;proxyip=10.0.0.1">받기</a>`;

      expect(readRecordList({ url: LIST_URL, html }, '3321')).toStrictEqual([
        {
          fileName: FIRST,
          url: `${BASE}/PHP/recorddownload.html?filename=${FIRST}&prefix=20261113&naesun=3321&proxyip=10.0.0.1`,
        },
      ]);
    });

    it('파일 이름만 적혀 있으면 화면의 다른 곳에서 값을 찾아 주소를 만든다', () => {
      const html = `
        <input type="hidden" name="prefix" value="rec01">
        <script>var proxyip = '10.0.0.2';</script>
        <td onclick="play('${FIRST}')">${FIRST}</td>
        <td>${SECOND}</td>`;

      expect(readRecordList({ url: LIST_URL, html }, '3321')).toStrictEqual([
        {
          fileName: FIRST,
          url: `${BASE}/PHP/recorddownload.html?filename=${FIRST}&prefix=rec01&naesun=3321&proxyip=10.0.0.2`,
        },
        {
          fileName: SECOND,
          url: `${BASE}/PHP/recorddownload.html?filename=${SECOND}&prefix=rec01&naesun=3321&proxyip=10.0.0.2`,
        },
      ]);
    });

    it('값을 찾지 못해도 주소는 만든다(빈 값으로). 같은 파일은 한 번만 적는다', () => {
      const html = `<td>${FIRST}</td><td>${FIRST}</td>`;

      expect(readRecordList({ url: LIST_URL, html }, '21')).toStrictEqual([
        {
          fileName: FIRST,
          url: `${BASE}/PHP/recorddownload.html?filename=${FIRST}&prefix=&naesun=0021&proxyip=`,
        },
      ]);
    });

    it('센트릭스가 붙인 이름이 아닌 것과 센트릭스 밖의 주소는 버린다', () => {
      const outside = `<a href="https://example.test/recorddownload.html?filename=${FIRST}">받기</a>`;
      const strange = '<td>report_20261113133731_mix.txt</td><td>memo.wav</td>';

      expect(readRecordList({ url: LIST_URL, html: outside }, '3321')).toStrictEqual([]);
      expect(readRecordList({ url: LIST_URL, html: strange }, '3321')).toStrictEqual([]);
    });

    it('파일이 없으면 빈 목록이다', () => {
      expect(readRecordList({ url: LIST_URL, html: '<table></table>' }, '3321')).toStrictEqual([]);
    });
  });

  describe('화면의 뼈대(연결 기록에 남기는 것)', () => {
    it('첫 파일 언저리를 잘라 숫자와 한글을 가린다', () => {
      const html = `<html><body><table><tr><td>김상담</td><td>010-1234-5678</td><td><a href="x">${FIRST}</a></td></tr></table></body></html>`;

      const shape = centrexPageShape(html);

      expect(shape).toContain('<td>가</td>');
      expect(shape).toContain('####-###########_##############_mix.wav');
      expect(shape).not.toMatch(/\d/u);
      expect(shape).not.toContain('김상담');
    });

    it('사람이 만지는 것과 함수 이름만 추린다. 숫자와 한글은 가리고 글 내용은 남기지 않는다', () => {
      const html = `<html><head><script>function go_auth(){ f.submit(); } function reload_img(){}</script></head>
        <body><p>홍길동 님 010-1234-5678 로 인증합니다</p>
        <form name="f1" method="post" action="captcha_check.php?seq=42">
          <img id="capimg" src="captcha_image.php?t=1700000000">
          <input type="text" name="code" maxlength="6"><input type="hidden" name="tel" value="01012345678">
          <a href="#" onclick="go_auth();">확인</a><a href="notice.html">공지</a>
        </form></body></html>`;

      const lines = centrexControlsShape(html);

      expect(lines).toStrictEqual([
        '<form name="f#" method="post" action="captcha_check.php?seq=##"> <img id="capimg" src="captcha_image.php?t=##########"> ' +
          '<input type="text" name="code" maxlength="#"> <input type="hidden" name="tel" value="###########"> ' +
          '<a href="#" onclick="go_auth();"> 함수 go_auth reload_img',
      ]);
      expect(lines.join(' ')).not.toMatch(/\d|홍길동|인증합니다|notice/u);
    });

    it('길면 몇 줄로 나누고, 그보다 길면 자른다. 추릴 것이 없으면 빈 목록이다', () => {
      const many = '<input type="text" name="field_with_a_long_name_for_the_test">'.repeat(40);

      const lines = centrexControlsShape(many);

      expect(lines).toHaveLength(3);
      expect(lines.every((line) => line.length <= 440)).toBe(true);
      expect(centrexControlsShape('<p>글만 있는 화면</p>')).toStrictEqual([]);
    });

    it('파일이 없으면 본문의 앞머리다. 길게 남기지 않는다', () => {
      const html = `<html><head><title>x</title></head><body>${'<p>내용 1</p>'.repeat(200)}</body></html>`;

      const shape = centrexPageShape(html);

      expect(shape.startsWith('<body>')).toBe(true);
      expect(shape.length).toBeLessThanOrEqual(420);
    });
  });
});
