import { Icon, Loader, t } from '@desk/ui';
import { useEffect, useRef } from 'react';

import { PageTurner } from '../layout/PageTurner';

import { CallRows } from './CallRows';
import { LoadFailed } from './LoadFailed';
import { HISTORY_PAGE_SIZE } from './history-conditions';
import { useHistoryState, useHistoryStore } from './history-context';

import type { ReactElement } from 'react';

function Pager(): ReactElement {
  const store = useHistoryStore();
  const { page, total, totalPages } = useHistoryState();
  return (
    <PageTurner
      page={page}
      size={HISTORY_PAGE_SIZE}
      total={total}
      totalPages={totalPages}
      unit={t('건')}
      onTurn={store.setPage}
    />
  );
}

function Table(): ReactElement {
  return (
    <table className="table calls-table">
      <thead>
        <tr>
          <th className="c-time">{t('시각')}</th>
          <th className="c-st">{t('상태')}</th>
          <th className="c-num">{t('고객 번호')}</th>
          <th className="c-region">{t('지역')}</th>
          <th className="c-brand">{t('브랜드')}</th>
          <th className="c-src">{t('유입 경로')}</th>
          <th className="c-who">{t('받은 사람')}</th>
          <th className="c-dur">{t('통화')}</th>
          <th className="c-memo">{t('메모')}</th>
        </tr>
      </thead>
      <tbody>
        <CallRows />
      </tbody>
    </table>
  );
}

function Body(): ReactElement {
  const store = useHistoryStore();
  const { status, calls } = useHistoryState();
  if (status === 'failed') {
    return <LoadFailed onRetry={store.reload} />;
  }
  if (status === 'loading') {
    return (
      <div className="empty">
        <Loader />
      </div>
    );
  }
  if (calls.length === 0) {
    return (
      <div className="empty">
        <Icon name="history" size={24} />
        <div className="empty__title">{t('통화 없음')}</div>
      </div>
    );
  }
  return <Table />;
}

// 통화 표. 칸 너비는 내용에 맞추고 메모 칸이 남는 폭을 가져간다. 좁아지면 메모부터 숨는다.
export function CallsTable(): ReactElement {
  const { status, range, filters, page } = useHistoryState();
  const scrollRef = useRef<HTMLDivElement>(null);

  // 날짜 · 거름 · 쪽을 바꾸면 처음부터 본다. 통화가 끝나 다시 받을 때는 보던 자리에 둔다.
  useEffect(() => {
    if (scrollRef.current !== null) {
      scrollRef.current.scrollTop = 0;
    }
  }, [range, filters, page]);

  return (
    <>
      <div ref={scrollRef} className="list-scroll">
        <Body />
      </div>
      {status === 'ready' && <Pager />}
    </>
  );
}
