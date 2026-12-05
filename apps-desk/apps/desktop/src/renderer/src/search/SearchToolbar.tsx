import { buttonClassName, formatPhone, IconButton, Segmented, t, Toggle } from '@desk/ui';

import { useLookupState } from '../desk/desk-context';
import { FilterMenu } from '../history/FilterMenu';
import { ALL, idOf, keyOf, namedOptions } from '../history/filter-options';

import { useSearchState, useSearchStore } from './search-context';

import type { SearchPeriod } from './search-conditions';
import type { SegmentedOption } from '@desk/ui';
import type { ReactElement } from 'react';

const PERIODS: readonly SegmentedOption<SearchPeriod>[] = [
  { value: '7d', label: '7일' },
  { value: '30d', label: '30일' },
  { value: 'all', label: '전체' },
];

// 도구 줄: 번호 조건 · 기간 · 거름. 찾는 글자는 제목 줄의 검색 칸에서 넣는다.
export function SearchToolbar(): ReactElement {
  const store = useSearchStore();
  const { callerNumber, period, filters } = useSearchState();
  const lookups = useLookupState();

  return (
    <div className="toolbar">
      <span className="toolbar__title">{t('검색')}</span>
      {callerNumber !== null && (
        <span className={buttonClassName({ size: 's' }, 'filter-btn filter-chip')} data-set="true">
          {t('고객 번호')} <b>{formatPhone(callerNumber)}</b>
          <IconButton
            size="s"
            icon="x"
            label={t('번호 조건 지우기')}
            onClick={() => {
              store.setCallerNumber(null);
            }}
          />
        </span>
      )}
      <Segmented
        size="s"
        label={t('기간')}
        value={period}
        options={PERIODS.map((option) => ({ ...option, label: t(option.label) }))}
        onChange={store.setPeriod}
      />
      <span className="toolbar__sep" aria-hidden="true" />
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
        // 그만둔 사람이 받은 지난 통화도 찾을 수 있게 모두 보인다.
        options={namedOptions(lookups.users)}
        onChange={(value) => {
          store.setFilters({ answeredByUserId: keyOf(value) });
        }}
      />
    </div>
  );
}
