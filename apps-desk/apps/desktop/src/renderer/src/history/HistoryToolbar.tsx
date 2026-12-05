import { Button, DateSelector, SearchInput, t, Toggle } from '@desk/ui';

import { STATUS_LOOK } from '../desk/call-format';
import { useLookupState } from '../desk/desk-context';

import { FilterMenu } from './FilterMenu';
import { ALL, idOf, keyOf, namedOptions } from './filter-options';
import { NO_FILTERS } from './history-conditions';
import { useHistoryState, useHistoryStore } from './history-context';
import { dateOf, toDateRange, toHistoryRange } from './history-dates';

import type { MenuChoiceOption } from '@desk/ui';
import type { ReactElement } from 'react';

// 서버가 한 번에 받는 찾는 글자의 길이.
const QUERY_MAX_LENGTH = 50;
// 끝난 통화의 결과로만 거른다. 울리는 중인 통화는 상담 화면에서 본다.
const STATUSES = ['ANSWERED', 'MISSED', 'UNKNOWN'] as const;
function statusOptions(): readonly MenuChoiceOption[] {
  return [
    { value: ALL, label: t('전체') },
    ...STATUSES.map((status) => ({ value: status, label: t(STATUS_LOOK[status].label) })),
  ];
}

// 도구 줄: 날짜 고르기 · 거름 · 번호나 메모로 거르기.
export function HistoryToolbar(): ReactElement {
  const store = useHistoryStore();
  const { range, filters, today } = useHistoryState();
  const lookups = useLookupState();
  const filtered = JSON.stringify(filters) !== JSON.stringify(NO_FILTERS);

  return (
    <div className="toolbar">
      <span className="toolbar__title">{t('수신 기록')}</span>
      <DateSelector
        value={toDateRange(range)}
        today={dateOf(today)}
        onChange={(next) => {
          store.setRange(toHistoryRange(next));
        }}
      />
      <span className="toolbar__sep" aria-hidden="true" />
      <div className="toolbar__filters">
        <Toggle
          icon="user"
          pressed={filters.mine}
          onPressedChange={(mine) => {
            store.setFilters({ mine });
          }}
        >
          {t('내가 받은 전화')}
        </Toggle>
        <FilterMenu
          label={t('상태')}
          value={filters.status ?? ALL}
          options={statusOptions()}
          onChange={(value) => {
            store.setFilters({
              status: STATUSES.find((status) => status === value) ?? null,
            });
          }}
        />
        <FilterMenu
          label={t('브랜드')}
          value={filters.brand === null ? ALL : String(filters.brand)}
          options={[...namedOptions(lookups.brands), { value: 'none', label: t('브랜드 미확인') }]}
          onChange={(value) => {
            store.setFilters({ brand: value === 'none' ? 'none' : idOf(value) });
          }}
        />
        <FilterMenu
          label={t('지역')}
          value={filters.regionId ?? ALL}
          options={namedOptions(lookups.regions)}
          onChange={(value) => {
            store.setFilters({ regionId: keyOf(value) });
          }}
        />
        <FilterMenu
          label={t('유입 경로')}
          value={filters.inflowSourceId === null ? ALL : String(filters.inflowSourceId)}
          options={namedOptions(lookups.inflowSources)}
          onChange={(value) => {
            store.setFilters({ inflowSourceId: idOf(value) });
          }}
        />
        <FilterMenu
          label={t('받은 사람')}
          value={filters.answeredByUserId ?? ALL}
          // 그만둔 사람이 받은 지난 통화도 걸러 볼 수 있게 모두 보인다.
          options={namedOptions(lookups.users)}
          onChange={(value) => {
            store.setFilters({ answeredByUserId: keyOf(value) });
          }}
        />
        {filtered && (
          <Button variant="accentText" size="s" onClick={store.resetFilters}>
            {t('초기화')}
          </Button>
        )}
      </div>
      <div className="toolbar__end">
        <SearchInput
          label={t('번호나 메모로 거르기')}
          placeholder={t('번호 · 메모')}
          autoComplete="off"
          maxLength={QUERY_MAX_LENGTH}
          value={filters.query}
          onChange={(event) => {
            store.setFilters({ query: event.target.value });
          }}
        />
      </div>
    </div>
  );
}
