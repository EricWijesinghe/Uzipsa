import { cx } from '../internal/cx';

import type { ComponentProps, ReactElement } from 'react';

// 선 하나로 줄을 나누는 표. 안에는 <thead> · <tbody> 를 그대로 넣는다.
// 고른 줄은 <tr aria-selected="true">, 숫자 칸은 class="num".
export function Table({ className, children, ...rest }: ComponentProps<'table'>): ReactElement {
  return (
    <div className="table-wrap">
      <table {...rest} className={cx('table', className)}>
        {children}
      </table>
    </div>
  );
}
