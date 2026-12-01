import { cx } from '../internal/cx';

import type { ComponentProps, ReactElement, ReactNode } from 'react';

export function Card({ className, ...rest }: ComponentProps<'div'>): ReactElement {
  return <div {...rest} className={cx('card', className)} />;
}

export interface PaneHeadProps {
  readonly title: string;
  // 제목 옆의 작은 숫자 · 상태(예: '14통').
  readonly meta?: ReactNode;
  // 오른쪽 끝의 도구(아이콘 버튼 등).
  readonly actions?: ReactNode;
  readonly className?: string;
}

// 칸 맨 위의 제목 줄.
export function PaneHead({ title, meta, actions, className }: PaneHeadProps): ReactElement {
  return (
    <div className={cx('pane-head', className)}>
      <h2 className="pane-head__title">{title}</h2>
      {meta !== undefined && <span className="pane-head__meta">{meta}</span>}
      {actions !== undefined && <div className="pane-head__end">{actions}</div>}
    </div>
  );
}

export function GroupHead({ className, ...rest }: ComponentProps<'div'>): ReactElement {
  return <div {...rest} className={cx('group-head', className)} />;
}
