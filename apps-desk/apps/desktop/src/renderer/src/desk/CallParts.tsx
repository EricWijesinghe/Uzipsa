import { Badge, formatPhone, Icon, IconButton, Menu, t, Tooltip } from '@desk/ui';

import { useBrandEntries } from './call-edits';
import { STATUS_LOOK } from './call-format';
import { useDeskStores } from './desk-context';
import { useCopy } from './use-copy';

import type { CallStatus } from '@desk/api';
import type { ReactElement } from 'react';

export interface StatusBadgeProps {
  readonly status: CallStatus;
  readonly large?: boolean;
}

export function StatusBadge({ status, large = false }: StatusBadgeProps): ReactElement {
  const look = STATUS_LOOK[status];
  return (
    <Badge tone={look.tone} size={large ? 'l' : 'm'}>
      {t(look.label)}
    </Badge>
  );
}

// 050 이 어느 브랜드 것인지 모를 때 브랜드 자리에 놓는 단추. 누르면 고를 브랜드가 펼쳐진다.
function BrandPicker({ callId }: { readonly callId: number }): ReactElement {
  const { lookups } = useDeskStores();
  const brands = useBrandEntries(callId);
  return (
    <Menu
      sections={[brands]}
      onOpen={lookups.refresh}
      trigger={
        <button
          type="button"
          className="ident__brand ident__brand--none"
          disabled={brands.length === 0}
        >
          <Icon name="alert" size={16} />
          {t('브랜드 정하기')}
          <Icon name="chevron-down" size={14} />
        </button>
      }
    />
  );
}

export interface CallIdentProps {
  readonly callId: number;
  readonly brandName: string | null;
  readonly regionName: string | null;
  readonly district: string | null;
  readonly inflowSourceName: string | null;
  readonly virtualNumber: string | null;
  readonly callerNumber: string | null;
  // 이 번호로 전에 온 통화 수. 번호를 숨긴 전화는 셀 수 없어서 null 이다.
  readonly previousCalls: number | null;
  // 전에 온 적이 없을 때 "첫 문의"라고 적을지. 울리는 통화에서만 적는다.
  readonly showFirst: boolean;
}

export interface IdentHeroProps {
  readonly callId: number;
  readonly brandName: string | null;
  readonly regionName: string | null;
  readonly district: string | null;
  // 수신 기록의 상세 칸처럼 좁은 자리에서는 한 단계 작게 그린다.
  readonly compact?: boolean;
}

// 브랜드와 지역. 브랜드를 모르면 그 자리에 브랜드를 정하는 단추가 온다.
export function IdentHero(props: IdentHeroProps): ReactElement {
  const { brandName, regionName, district, compact = false } = props;
  return (
    <div className={compact ? 'ident__hero ident__hero--m' : 'ident__hero'}>
      {brandName === null ? (
        <BrandPicker callId={props.callId} />
      ) : (
        <span className="ident__brand">{brandName}</span>
      )}
      {regionName === null ? (
        <span className="ident__region ident__region--none">{t('지역 모름')}</span>
      ) : (
        <>
          <span className="ident__region">{regionName}</span>
          {district !== null && <span className="ident__district">{district}</span>}
        </>
      )}
    </div>
  );
}

export interface IdentSubProps {
  readonly regionName: string | null;
  readonly inflowSourceName: string | null;
  readonly virtualNumber: string | null;
}

// 유입 경로와 걸려 온 050.
export function IdentSub({
  regionName,
  inflowSourceName,
  virtualNumber,
}: IdentSubProps): ReactElement {
  return (
    <div className="ident__sub">
      {(inflowSourceName !== null || regionName !== null) && (
        <>
          <span>{inflowSourceName ?? t('유입 경로 없음')}</span>
          <i aria-hidden="true" />
        </>
      )}
      {virtualNumber !== null && (
        <Tooltip label={t('걸려 온 050')}>
          <span className="ident__vn">{formatPhone(virtualNumber)}</span>
        </Tooltip>
      )}
    </div>
  );
}

// 받는 순간 먼저 읽혀야 하는 것: 어느 브랜드 · 어디서(지역) · 누가(번호).
export function CallIdent(props: CallIdentProps): ReactElement {
  const { brandName, regionName, district, inflowSourceName, virtualNumber, callerNumber } = props;
  const previous = props.previousCalls ?? 0;

  return (
    <>
      <IdentHero
        callId={props.callId}
        brandName={brandName}
        regionName={regionName}
        district={district}
      />
      <IdentSub
        regionName={regionName}
        inflowSourceName={inflowSourceName}
        virtualNumber={virtualNumber}
      />
      <div className="ident__caller">
        {callerNumber === null ? (
          <span className="ident__hidden">{t('발신번호 표시 제한')}</span>
        ) : (
          <>
            <span className="ident__num selectable">{formatPhone(callerNumber)}</span>
            {previous > 0 && <Badge tone="ring">{t('{0}번째 문의', previous + 1)}</Badge>}
            {previous === 0 && props.showFirst && <Badge>{t('첫 문의')}</Badge>}
          </>
        )}
      </div>
    </>
  );
}

export function Greeting({ text }: { readonly text: string }): ReactElement {
  const copy = useCopy();
  return (
    <div className="greeting">
      <span className="greeting__label">{t('인사말')}</span>
      <span className="greeting__text selectable">{text}</span>
      <IconButton
        icon="copy"
        label={t('인사말 복사')}
        onClick={() => {
          copy(text, t('인사말을 복사했어요'));
        }}
      />
    </div>
  );
}

export interface TodayLineProps {
  readonly regionName: string | null;
  readonly inflowSourceName: string | null;
  // 오늘 같은 지역 · 같은 유입 경로로 온 전화 가운데 몇 번째인지(이 통화 포함).
  readonly sameRegionCount: number | null;
  readonly sameInflowSourceCount: number | null;
}

export function TodayLine(props: TodayLineProps): ReactElement | null {
  const region = props.regionName !== null && props.sameRegionCount !== null;
  const inflow = props.inflowSourceName !== null && props.sameInflowSourceCount !== null;
  if (!region && !inflow) {
    return null;
  }
  return (
    <div className="today-line">
      {region && (
        <span>
          {t('오늘 {0}', props.regionName)} <b>{t('{0}번째', props.sameRegionCount)}</b>
        </span>
      )}
      {inflow && (
        <span>
          {props.inflowSourceName} <b>{t('{0}번째', props.sameInflowSourceCount)}</b>
        </span>
      )}
    </div>
  );
}
