import { describe, expect, it } from 'vitest';

import { browserUserAgent, plainUserAgent } from './user-agent';

const BEFORE_NAME =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko)';
const AFTER_NAME = 'Chrome/156.0.0.0 Electron/45.2.3 Safari/537.36';

describe('서버로 보내는 프로그램 표시', () => {
  it('한글 이름 토막을 영문 이름과 버전으로 바꾸고 나머지는 그대로 둔다', () => {
    // Electron 은 이름의 빈칸을 뺀 채 넣는다.
    const installed = `${BEFORE_NAME} 상담데스크/0.1.0 ${AFTER_NAME}`;

    expect(plainUserAgent(installed, '0.1.0')).toBe(
      `${BEFORE_NAME} uzipsa-desk/0.1.0 ${AFTER_NAME}`,
    );
  });

  it('바꾼 뒤에는 영문 · 숫자 · 기호만 남는다', () => {
    const installed = `${BEFORE_NAME} 상담데스크/0.1.0 ${AFTER_NAME} 한글`;

    expect(plainUserAgent(installed, '0.1.0')).toMatch(/^[\x20-\x7E]+$/);
  });

  it('이름이 영문이면 건드리지 않는다', () => {
    const development = `${BEFORE_NAME} ${AFTER_NAME}`;

    expect(plainUserAgent(development, '0.1.0')).toBe(development);
  });

  it('버전에 바꿈 기호로 읽힐 글자가 있어도 그대로 넣는다', () => {
    expect(plainUserAgent('상담데스크/1 Chrome/1', '1.0.0-$&')).toBe(
      'uzipsa-desk/1.0.0-$& Chrome/1',
    );
  });
});

describe('남의 웹 페이지를 여는 창의 프로그램 표시', () => {
  it('우리 이름과 Electron 토막을 빼 보통 브라우저의 모양으로 만든다', () => {
    const ours = `${BEFORE_NAME} uzipsa-desk/0.1.0 ${AFTER_NAME}`;

    expect(browserUserAgent(ours)).toBe(`${BEFORE_NAME} Chrome/156.0.0.0 Safari/537.36`);
  });

  it('뺄 토막이 없으면 그대로다', () => {
    const plain = `${BEFORE_NAME} Chrome/156.0.0.0 Safari/537.36`;

    expect(browserUserAgent(plain)).toBe(plain);
  });
});
