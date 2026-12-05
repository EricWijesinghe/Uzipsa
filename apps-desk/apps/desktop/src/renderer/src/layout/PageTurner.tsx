import { IconButton, t } from '@desk/ui';

import type { ReactElement } from 'react';

export interface PageTurnerProps {
  // 0 부터 센다.
  readonly page: number;
  // 한 쪽에 들어가는 수.
  readonly size: number;
  readonly total: number;
  readonly totalPages: number;
  // 세는 말("건" · "명").
  readonly unit: string;
  readonly onTurn: (page: number) => void;
}

// 목록 아래의 쪽 넘기기: "1–50 / 123건"과 이전 쪽 · 다음 쪽.
export function PageTurner(props: PageTurnerProps): ReactElement {
  const { page, size, total, totalPages, unit, onTurn } = props;
  const first = page * size + 1;
  const last = Math.min(total, (page + 1) * size);
  return (
    <div className="pager">
      <span>
        {total > 0 && `${first}–${last} / `}
        {total}
        {unit}
      </span>
      <span className="pager__end">
        <IconButton
          icon="chevron-left"
          label={t('이전 쪽')}
          disabled={page === 0}
          onClick={() => {
            onTurn(page - 1);
          }}
        />
        <IconButton
          icon="chevron-right"
          label={t('다음 쪽')}
          disabled={page >= totalPages - 1}
          onClick={() => {
            onTurn(page + 1);
          }}
        />
      </span>
    </div>
  );
}
