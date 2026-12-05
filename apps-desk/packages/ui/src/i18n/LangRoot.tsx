import { Fragment } from 'react';

import { useLang } from './use-lang';

import type { ReactElement, ReactNode } from 'react';

// 언어가 바뀌면 안쪽 화면을 새 말로 다시 그린다. 저장소(통화 · 메모 · 탭)는 화면 밖에 있어 그대로 남는다.
export function LangRoot({ children }: { readonly children: ReactNode }): ReactElement {
  return <Fragment key={useLang()}>{children}</Fragment>;
}
