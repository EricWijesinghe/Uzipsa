import { ContextMenu, Empty, formatWhen, Loader, t } from '@desk/ui';
import { useEffect, useRef } from 'react';

import { useCopy } from '../desk/use-copy';
import { LoadFailed } from '../history/LoadFailed';
import { PageTurner } from '../layout/PageTurner';
import { KEEP_DETAIL_ATTRIBUTE } from '../layout/SplitPane';
import { useSyncedNow } from '../live/use-synced-now';

import { Marked, MarkedNumber } from './Marked';
import { groupKeyOf, SEARCH_PAGE_SIZE } from './search-conditions';
import { useSearchState, useSearchStore } from './search-context';

import type { CallerGroup } from '@desk/api';
import type { MenuSections } from '@desk/ui';
import type { KeyboardEvent, ReactElement } from 'react';

// 묶음의 오른쪽 클릭 메뉴. 번호를 숨긴 묶음에는 없다.
function useGroupMenu(callerNumber: string | null): MenuSections {
  const store = useSearchStore();
  const copy = useCopy();
  if (callerNumber === null) {
    return [];
  }
  return [
    [
      {
        kind: 'item',
        label: t('번호 복사'),
        icon: 'copy',
        onSelect: () => {
          copy(callerNumber, t('번호를 복사했어요'));
        },
      },
      {
        kind: 'item',
        label: t('이 번호만 보기'),
        icon: 'filter',
        onSelect: () => {
          store.setCallerNumber(callerNumber);
        },
      },
    ],
  ];
}

interface GroupRowProps {
  readonly group: CallerGroup;
  readonly query: string;
  // 서버 시각으로 본 지금. 마지막 통화가 오늘이면 시각만, 아니면 날짜도 적는다.
  readonly now: Date;
  readonly selected: boolean;
  readonly onSelect: () => void;
  readonly onKeyDown: (event: KeyboardEvent<HTMLButtonElement>) => void;
}

// 고객 번호 하나의 줄: 번호 · 마지막 지역과 받은 사람들 · 최근 메모 한 줄 · 마지막 통화 때 · 건수.
function GroupRow(props: GroupRowProps): ReactElement {
  const { group, query, now, selected, onSelect, onKeyDown } = props;
  const menu = useGroupMenu(group.callerNumber);
  const where = [group.lastRegionName, group.lastDistrict].filter(Boolean).join(' ');
  // 통화는 최근 것부터 온다. 메모가 있는 가장 최근 통화의 첫 줄을 보인다.
  const memo = group.calls.find((call) => call.memo !== null && call.memo !== '')?.memo ?? null;
  // 떠 있는 오른쪽 칸은 바깥을 누르면 닫힌다. 다른 번호를 누른 것은 닫지 않고 그 번호로 바꾼다.
  const keepDetail = { [KEEP_DETAIL_ATTRIBUTE]: '' };

  return (
    <ContextMenu sections={menu}>
      <button
        {...keepDetail}
        type="button"
        className="row group-row"
        data-group={groupKeyOf(group.callerNumber)}
        aria-current={selected ? true : undefined}
        onClick={onSelect}
        onKeyDown={onKeyDown}
      >
        <span className="row__main">
          <span className="row__title">
            {group.callerNumber === null ? (
              t('발신번호 표시 제한')
            ) : (
              <MarkedNumber number={group.callerNumber} query={query} />
            )}
          </span>
          <span className="group-row__meta">
            {where === '' ? t('지역 모름') : where}
            {group.agentNames.length > 0 && ` · ${group.agentNames.join(', ')}`}
          </span>
          {memo !== null && (
            <span className="row__sub ellipsis group-row__memo">
              <Marked text={memo.split('\n')[0] ?? ''} query={query} />
            </span>
          )}
        </span>
        <span className="row__end">
          <span className="group-row__time">{formatWhen(group.lastCallAt, now)}</span>
          <span className="group-row__count">
            {group.matchedCount < group.totalCallCount ? (
              <>
                <b>{group.matchedCount}</b> / {t('{0}건', group.totalCallCount)}
              </>
            ) : (
              t('{0}건', group.totalCallCount)
            )}
          </span>
        </span>
      </button>
    </ContextMenu>
  );
}

function Rows(): ReactElement {
  const store = useSearchStore();
  const { q, groups, selected } = useSearchState();
  const now = useSyncedNow();
  const index = groups.findIndex((group) => groupKeyOf(group.callerNumber) === selected);

  // 화살표 위아래로 고른 번호를 옮기고(초점도 따라간다), 고른 번호가 없으면 첫 번호부터다.
  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>): void => {
    if (event.altKey || event.ctrlKey || event.metaKey) {
      return;
    }
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const step = event.key === 'ArrowDown' ? 1 : -1;
      const next = groups[index < 0 ? 0 : Math.max(0, Math.min(groups.length - 1, index + step))];
      if (next !== undefined) {
        const key = groupKeyOf(next.callerNumber);
        store.select(key);
        event.currentTarget.parentElement
          ?.querySelector<HTMLElement>(`[data-group="${key}"]`)
          ?.focus();
      }
    }
  };

  return (
    <>
      {groups.map((group) => {
        const key = groupKeyOf(group.callerNumber);
        return (
          <GroupRow
            key={key}
            group={group}
            query={q}
            now={now}
            selected={key === selected}
            onSelect={() => {
              store.select(key);
            }}
            onKeyDown={onKeyDown}
          />
        );
      })}
    </>
  );
}

function Body(): ReactElement {
  const store = useSearchStore();
  const { status, groups } = useSearchState();
  if (status === 'failed') {
    return <LoadFailed title={t('기록을 불러오지 못했어요')} onRetry={store.reload} />;
  }
  if (status === 'loading') {
    return (
      <div className="empty">
        <Loader />
      </div>
    );
  }
  if (groups.length === 0) {
    return <Empty icon="search" title={t('찾은 기록 없음')} />;
  }
  return <Rows />;
}

// 왼쪽 칸: 고객 번호별 결과. 찾는 글자가 없으면 최근에 전화한 고객들이다.
export function SearchResults(): ReactElement {
  const store = useSearchStore();
  const state = useSearchState();
  const { q, callerNumber, period, filters, page, status, total, totalPages } = state;
  const query = q.trim();
  const scrollRef = useRef<HTMLDivElement>(null);

  // 조건이나 쪽을 바꾸면 처음부터 본다.
  useEffect(() => {
    if (scrollRef.current !== null) {
      scrollRef.current.scrollTop = 0;
    }
  }, [q, callerNumber, period, filters, page]);

  return (
    <>
      <div className="pane-head">
        <span className="pane-head__title">{query === '' ? t('최근 고객') : `“${query}”`}</span>
        {status === 'ready' && <span className="pane-head__meta">{t('{0}명', total)}</span>}
      </div>
      <div ref={scrollRef} className="pane__scroll">
        <Body />
      </div>
      {status === 'ready' && (
        <PageTurner
          page={page}
          size={SEARCH_PAGE_SIZE}
          total={total}
          totalPages={totalPages}
          unit={t('명')}
          onTurn={store.setPage}
        />
      )}
    </>
  );
}
