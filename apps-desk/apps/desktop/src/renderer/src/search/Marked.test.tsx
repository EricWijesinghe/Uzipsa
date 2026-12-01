import { render } from '@testing-library/react';
import { describe, expect, it } from 'vitest';

import { Marked, MarkedNumber } from './Marked';

function marks(container: HTMLElement): (string | null)[] {
  return [...container.querySelectorAll('mark')].map((mark) => mark.textContent);
}

describe('찾은 글자 표시', () => {
  it('글에서 찾는 글자가 나오는 곳마다 표시한다. 글은 그대로다', () => {
    const { container } = render(<Marked text="견적 안내, 견적서 보냄" query=" 견적 " />);

    expect(container).toHaveTextContent('견적 안내, 견적서 보냄');
    expect(marks(container)).toStrictEqual(['견적', '견적']);
  });

  it('찾는 글자가 없거나 글에 없으면 표시하지 않는다', () => {
    const none = render(<Marked text="32평 견적 안내" query="" />);
    const absent = render(<Marked text="32평 견적 안내" query="베란다" />);

    expect(marks(none.container)).toStrictEqual([]);
    expect(marks(absent.container)).toStrictEqual([]);
    expect(absent.container).toHaveTextContent('32평 견적 안내');
  });

  it('대소문자를 가려 적힌 그대로 찾는다', () => {
    const { container } = render(<Marked text="LG 건조기, lg 세탁기" query="LG" />);

    expect(marks(container)).toStrictEqual(['LG']);
  });
});

describe('찾은 번호 표시', () => {
  it('번호의 일부로 찾았으면 하이픈을 넣어 보이는 글자에서 같은 숫자 자리를 표시한다', () => {
    const tail = render(<MarkedNumber number="01012345678" query="5678" />);
    const across = render(<MarkedNumber number="01012345678" query="345" />);

    expect(tail.container).toHaveTextContent('010-1234-5678');
    expect(marks(tail.container)).toStrictEqual(['5678']);
    // 하이픈을 사이에 둔 숫자도 한 덩어리로 표시한다.
    expect(marks(across.container)).toStrictEqual(['34-5']);
  });

  it('하이픈이나 빈칸을 섞어 쳐도 숫자만 보고 찾는다. 서버처럼 두 자리부터 번호로 본다', () => {
    const typed = render(<MarkedNumber number="01012345678" query="1234-56 78" />);
    const two = render(<MarkedNumber number="01012345678" query="78" />);
    const one = render(<MarkedNumber number="01012345678" query="8" />);

    expect(marks(typed.container)).toStrictEqual(['1234-5678']);
    expect(marks(two.container)).toStrictEqual(['78']);
    expect(marks(one.container)).toStrictEqual([]);
  });

  it('글자로 찾았거나 번호에 없는 숫자면 표시하지 않는다', () => {
    const text = render(<MarkedNumber number="01012345678" query="견적" />);
    const absent = render(<MarkedNumber number="01012345678" query="9999" />);

    expect(marks(text.container)).toStrictEqual([]);
    expect(marks(absent.container)).toStrictEqual([]);
    expect(absent.container).toHaveTextContent('010-1234-5678');
  });
});
