import { describe, expect, it } from 'vitest';

import { buildUrl } from './url';

describe('주소 만들기', () => {
  it('조건이 없으면 경로만 붙인다', () => {
    expect(buildUrl('http://server.test', '/v1/desk/calls')).toBe(
      'http://server.test/v1/desk/calls',
    );
    expect(buildUrl('http://server.test', '/v1/desk/calls', {})).toBe(
      'http://server.test/v1/desk/calls',
    );
  });

  it('서버 주소 끝의 / 는 겹치지 않게 뗀다. 같은 출처면 경로부터 시작한다', () => {
    expect(buildUrl('http://server.test/', '/v1/desk/calls')).toBe(
      'http://server.test/v1/desk/calls',
    );
    expect(buildUrl('', '/v1/desk/calls', { page: 1 })).toBe('/v1/desk/calls?page=1');
  });

  it('비어 있는 조건(undefined · null · 빈 글자)은 보내지 않는다. false 와 0 은 보낸다', () => {
    const url = buildUrl('http://server.test', '/v1/desk/calls', {
      q: '',
      brandId: undefined,
      status: null,
      mine: false,
      page: 0,
    });

    expect(url).toBe('http://server.test/v1/desk/calls?mine=false&page=0');
  });

  it('한글과 기호는 주소에 맞게 바꾼다', () => {
    const url = new URL(
      buildUrl('http://server.test', '/v1/desk/calls', { q: '32평 견적 & 입주', district: '북구' }),
    );

    expect(url.searchParams.get('q')).toBe('32평 견적 & 입주');
    expect(url.searchParams.get('district')).toBe('북구');
  });

  it('글자 · 숫자 · 참거짓이 아닌 값은 실수이므로 던진다', () => {
    expect(() => buildUrl('http://server.test', '/v1/desk/calls', { from: new Date(0) })).toThrow(
      TypeError,
    );
  });
});
