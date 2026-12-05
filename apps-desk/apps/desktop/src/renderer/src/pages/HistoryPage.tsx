import { shiftRange, t } from '@desk/ui';
import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router';

import { CallDetailPane } from '../history/CallDetailPane';
import { CallsTable } from '../history/CallsTable';
import { HistoryToolbar } from '../history/HistoryToolbar';
import {
  useHistoryDetailState,
  useHistoryDetailStore,
  useHistoryState,
  useHistoryStore,
} from '../history/history-context';
import {
  dateOf,
  rangeFromSearch,
  searchWithRange,
  toDateRange,
  toHistoryRange,
} from '../history/history-dates';
import { SplitPane } from '../layout/SplitPane';

import type { ReactElement } from 'react';

// 보는 날짜를 주소에 남긴다(?date= · ?from=&to=). 오늘 하루를 볼 때는 적지 않는다.
// 주소에 날짜가 있으면 그것을 고르고, 없으면(왼쪽 메뉴로 들어왔으면) 보던 날짜를 주소에 적는다.
function useRangeInAddress(): void {
  const store = useHistoryStore();
  const { range, today } = useHistoryState();
  const [search, setSearch] = useSearchParams();
  const inAddress = rangeFromSearch(search, today);
  const from = inAddress?.from ?? null;
  const to = inAddress?.to ?? null;
  // 주소의 날짜는 주소가 바뀌었을 때 한 번만 받아들인다 — 그 뒤에 고른 날짜를 주소가 되돌리지 않게.
  const adoptedRef = useRef<string | null>(null);

  useEffect(() => {
    const asked = from === null || to === null ? null : `${from}~${to}`;
    if (asked !== adoptedRef.current) {
      adoptedRef.current = asked;
      if (from !== null && to !== null) {
        store.setRange({ from, to });
      }
    }
    const now = store.getState();
    const next = searchWithRange(search, now.range, now.today);
    if (next.toString() !== search.toString()) {
      setSearch(next, { replace: true });
    }
    // range · today 는 값을 읽지 않고, 바뀌면 주소를 다시 맞추려고 넣는다.
  }, [store, search, from, to, range, today, setSearch]);
}

// Alt+← · → 로 전날 · 다음 날(기간이면 그 길이만큼)로 옮긴다.
function useDateShortcuts(): void {
  const store = useHistoryStore();

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent): void => {
      const direction = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
      if (direction === undefined || !event.altKey || event.ctrlKey || event.metaKey) {
        return;
      }
      event.preventDefault();
      const { range, today } = store.getState();
      const next = shiftRange(toDateRange(range), direction === 1 ? 1 : -1, {
        today: dateOf(today),
      });
      if (next !== null) {
        store.setRange(toHistoryRange(next));
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [store]);
}

export function HistoryPage(): ReactElement {
  const store = useHistoryStore();
  const details = useHistoryDetailStore();
  const selected = useHistoryDetailState().callId !== null;
  useRangeInAddress();
  useDateShortcuts();
  // 이 화면이 떠 있는 동안만 통화와 고른 통화의 상세를 받아 온다.
  useEffect(() => store.watch(), [store]);
  useEffect(() => details.watch(), [details]);

  return (
    <>
      <h1 className="sr-only">{t('수신 기록')}</h1>
      <div className="page">
        <HistoryToolbar />
        <SplitPane
          storageKey="history"
          listLabel={t('통화 목록')}
          list={<CallsTable />}
          detail={selected ? <CallDetailPane /> : null}
          onCloseDetail={details.close}
        />
      </div>
    </>
  );
}
