import { cx } from '../internal/cx';

import type { ComponentProps, ReactElement, ReactNode } from 'react';

interface RowContent {
  // 줄 맨 앞의 아이콘 · 점.
  readonly leading?: ReactNode;
  readonly title: ReactNode;
  readonly description?: ReactNode;
  // 줄 오른쪽 끝(시각, 배지 등).
  readonly trailing?: ReactNode;
}

function Content({ leading, title, description, trailing }: RowContent): ReactElement {
  return (
    <>
      {leading}
      <span className="row__main">
        <span className="row__title">{title}</span>
        {description !== undefined && <span className="row__sub ellipsis">{description}</span>}
      </span>
      {trailing !== undefined && <span className="row__end">{trailing}</span>}
    </>
  );
}

export interface ListRowProps
  extends Omit<ComponentProps<'button'>, 'type' | 'title' | 'children'>, RowContent {
  // 지금 보고 있는 줄. 옅게 채워지고 왼쪽에 파랑 막대가 선다.
  readonly selected?: boolean;
}

// 누를 수 있는 목록 줄.
export function ListRow({
  selected = false,
  leading,
  title,
  description,
  trailing,
  className,
  ...rest
}: ListRowProps): ReactElement {
  return (
    <button
      {...rest}
      type="button"
      className={cx('row', className)}
      aria-current={selected ? true : undefined}
    >
      <Content leading={leading} title={title} description={description} trailing={trailing} />
    </button>
  );
}

export interface StaticListRowProps
  extends Omit<ComponentProps<'div'>, 'title' | 'children'>, RowContent {}

// 보기만 하는 목록 줄(다른 상담사 자리에서 울리는 전화처럼 누를 일이 없는 것).
export function StaticListRow({
  leading,
  title,
  description,
  trailing,
  className,
  ...rest
}: StaticListRowProps): ReactElement {
  return (
    <div {...rest} className={cx('row', className)}>
      <Content leading={leading} title={title} description={description} trailing={trailing} />
    </div>
  );
}
