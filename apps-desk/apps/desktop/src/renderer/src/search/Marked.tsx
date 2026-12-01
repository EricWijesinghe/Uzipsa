import { formatPhone } from '@desk/ui';

import type { ReactElement, ReactNode } from 'react';

export interface MarkedProps {
  readonly text: string;
  // 찾는 글자. 비어 있으면 표시하지 않는다.
  readonly query: string;
}

// 찾은 글자를 굵은 파랑으로 보인다. 적힌 그대로(대소문자를 가려) 찾는다.
export function Marked({ text, query }: MarkedProps): ReactElement {
  const needle = query.trim();
  if (needle === '') {
    return <>{text}</>;
  }
  const nodes: ReactNode[] = [];
  let from = 0;
  let at = text.indexOf(needle);
  while (at >= 0) {
    nodes.push(text.slice(from, at), <mark key={at}>{needle}</mark>);
    from = at + needle.length;
    at = text.indexOf(needle, from);
  }
  nodes.push(text.slice(from));
  return <>{nodes}</>;
}

export interface MarkedNumberProps {
  // 하이픈 없는 번호.
  readonly number: string;
  readonly query: string;
}

// 번호의 일부로 찾았으면, 하이픈을 넣어 보이는 글자에서 같은 숫자 자리를 표시한다.
export function MarkedNumber({ number, query }: MarkedNumberProps): ReactElement {
  const shown = formatPhone(number);
  const digits = query.replace(/[-\s]/g, '');
  // 서버는 숫자 2자리부터 번호로 찾는다.
  const start = /^\d{2,}$/.test(digits) ? number.indexOf(digits) : -1;
  // 보이는 글자에서 숫자가 놓인 자리들.
  const places = Array.from(shown.matchAll(/\d/g), (found) => found.index);
  const from = places[start];
  const to = places[start + digits.length - 1];
  if (start < 0 || from === undefined || to === undefined) {
    return <>{shown}</>;
  }
  return (
    <>
      {shown.slice(0, from)}
      <mark>{shown.slice(from, to + 1)}</mark>
      {shown.slice(to + 1)}
    </>
  );
}
