import { t } from '@desk/ui';
import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router';

import { SplitPane } from '../layout/SplitPane';
import { CallerThread } from '../search/CallerThread';
import { SearchResults } from '../search/SearchResults';
import { SearchToolbar } from '../search/SearchToolbar';
import { groupKeyOf } from '../search/search-conditions';
import { useSearchState, useSearchStore } from '../search/search-context';

import type { ReactElement } from 'react';

// 찾는 글자(?q=)와 번호 조건(?callerNumber=)을 주소에 남긴다.
// 주소에 둘 중 하나라도 있으면 그것으로 찾고(빈 q 는 "보던 검색을 지우라"는 뜻이다),
// 둘 다 없으면(왼쪽 메뉴로 들어왔으면) 보던 검색을 주소에 다시 적는다.
function useQueryInAddress(): void {
  const store = useSearchStore();
  const { q, callerNumber } = useSearchState();
  const [search, setSearch] = useSearchParams();
  const given = search.has('q') || search.has('callerNumber');
  const askedQ = search.get('q') ?? '';
  const askedNumber = search.get('callerNumber') ?? '';
  // 주소의 조건은 주소가 바뀌었을 때 한 번만 받아들인다 — 그 뒤에 바꾼 조건을 주소가 되돌리지 않게.
  const adoptedRef = useRef<string | null>(null);

  useEffect(() => {
    const asked = given ? JSON.stringify([askedQ, askedNumber]) : null;
    if (asked !== adoptedRef.current) {
      adoptedRef.current = asked;
      if (given) {
        store.search({ q: askedQ, callerNumber: askedNumber === '' ? null : askedNumber });
      }
    }
    const now = store.getState();
    const next = new URLSearchParams(search);
    next.delete('q');
    next.delete('callerNumber');
    if (now.q.trim() !== '') {
      next.set('q', now.q.trim());
    }
    if (now.callerNumber !== null) {
      next.set('callerNumber', now.callerNumber);
    }
    if (next.toString() !== search.toString()) {
      setSearch(next, { replace: true });
    }
    // q · callerNumber 는 값을 읽지 않고, 바뀌면 주소를 다시 맞추려고 넣는다.
  }, [store, search, given, askedQ, askedNumber, q, callerNumber, setSearch]);
}

export function SearchPage(): ReactElement {
  const store = useSearchStore();
  const { status, groups, selected } = useSearchState();
  useQueryInAddress();
  // 이 화면이 떠 있는 동안만 찾는다.
  useEffect(() => store.watch(), [store]);
  // 받아 오지 못한 동안에는 오른쪽 칸을 닫아 둔다 — 쥐고 있는 묶음은 앞 조건의 것이라 왼쪽과 어긋난다.
  const group =
    selected === null || status === 'failed'
      ? undefined
      : groups.find((each) => groupKeyOf(each.callerNumber) === selected);

  return (
    <>
      <h1 className="sr-only">{t('검색')}</h1>
      <div className="page">
        <SearchToolbar />
        <SplitPane
          storageKey="search"
          listLabel={t('고객 번호별 결과')}
          list={<SearchResults />}
          detail={group === undefined ? null : <CallerThread key={selected} group={group} />}
          onCloseDetail={() => {
            store.select(null);
          }}
        />
      </div>
    </>
  );
}
