import { describe, expect, it } from 'vitest';

import { isLogEntry, LOG_TEXT_MAX_LENGTH, maskPhones, toLogLine, withoutQuery } from './log';

describe('연결 기록에 남기는 줄', () => {
  it('정해 둔 곳(서버 · 키폰 · 업데이트)의 글만 받는다', () => {
    expect(isLogEntry({ area: 'server', text: '실시간 연결 붙음' })).toBe(true);
    expect(isLogEntry({ area: 'keyphone', text: '키폰과 끊김' })).toBe(true);
    expect(isLogEntry({ area: 'update', text: '새 버전을 받지 못함' })).toBe(true);

    for (const value of [
      { area: 'calls', text: '통화' },
      { area: 'server', text: '' },
      { area: 'server', text: 1 },
      { area: 'server', text: 'x'.repeat(2001) },
      { area: 'server' },
      { text: '실시간 연결 붙음' },
      'server',
      null,
      undefined,
    ]) {
      expect(isLogEntry(value)).toBe(false);
    }
  });

  it('전화번호는 가운데 자리를 가린다. 앞 세 자리와 끝 네 자리는 남긴다', () => {
    expect(maskPhones('상대 01012345678 내 키폰 07012340002 지역 0212345678')).toBe(
      '상대 010****5678 내 키폰 070****0002 지역 021***5678',
    );
  });

  it('전화번호가 아닌 수는 그대로 둔다(통화 식별자 · 채널 이름 · 짧은 수)', () => {
    const text = 'UNIQUEID:1319339116.486 CHANNEL:SIP/3321-09b2a738 status=-2 exten=3877';

    expect(maskPhones(text)).toBe(text);
  });

  it('한 줄로 적는다: 줄바꿈 · 탭 같은 글자는 빈칸으로 바꾼다', () => {
    expect(toLogLine('첫 줄\r\n둘째 줄\t끝\u2028다음\u0000')).toBe('첫 줄  둘째 줄 끝 다음 ');
  });

  it('길면 자르고, 전화번호를 가린 뒤에 적는다', () => {
    expect(toLogLine('x'.repeat(LOG_TEXT_MAX_LENGTH + 100))).toHaveLength(LOG_TEXT_MAX_LENGTH);
    expect(toLogLine('message=01012345678 은 없는 번호')).toBe('message=010****5678 은 없는 번호');
  });

  it('주소는 물음표 뒤를 버린다', () => {
    expect(withoutQuery('https://api.example.test/v1/desk/calls/by-caller?q=01012345678')).toBe(
      'https://api.example.test/v1/desk/calls/by-caller',
    );
    expect(withoutQuery('wss://api.example.test/ws')).toBe('wss://api.example.test/ws');
    expect(withoutQuery('app://desk/index.html#/settings')).toBe('app://desk/index.html');
  });
});
