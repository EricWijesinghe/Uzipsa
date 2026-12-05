import { Badge, formatDuration, formatPhone, formatWhen, IconButton, Loader, t } from '@desk/ui';

import { CallInfo, SameCallerLink } from '../desk/CallInfo';
import { IdentHero, IdentSub, StatusBadge } from '../desk/CallParts';
import { MemoField } from '../desk/MemoSection';
import { talkSeconds } from '../desk/call-format';
import { useCopy } from '../desk/use-copy';
import { useLiveStore } from '../live/live-context';

import { LoadFailed } from './LoadFailed';
import { useHistoryDetailState, useHistoryDetailStore } from './history-context';
import { useOpenInDesk } from './use-open-in-desk';

import type { CallDetail } from '@desk/api';
import type { ReactElement } from 'react';

// 머리 줄: 번호 복사 · 상담 화면에서 열기 · 닫기. 상세를 아직 못 받았으면 닫기만 있다.
function Head({ detail }: { readonly detail: CallDetail | null }): ReactElement {
  const store = useHistoryDetailStore();
  const copy = useCopy();
  const openInDesk = useOpenInDesk();
  const number = detail?.callerNumber ?? null;

  return (
    <div className="pane-head">
      <h2 className="pane-head__title">{t('통화 상세')}</h2>
      <div className="pane-head__end">
        {number !== null && (
          <IconButton
            icon="copy"
            label={t('번호 복사')}
            onClick={() => {
              copy(number, t('번호를 복사했어요'));
            }}
          />
        )}
        {detail !== null && (
          <IconButton
            icon="arrow-up-right"
            label={t('상담 화면에서 열기')}
            shortcut="Enter"
            onClick={() => {
              openInDesk(detail.callId);
            }}
          />
        )}
        <IconButton icon="x" label={t('상세 닫기')} shortcut="Esc" onClick={store.close} />
      </div>
    </div>
  );
}

function Caller({ detail }: { readonly detail: CallDetail }): ReactElement {
  if (detail.callerNumber === null) {
    return (
      <div className="detail__caller">
        <span className="detail__num t-3">{t('발신번호 표시 제한')}</span>
      </div>
    );
  }
  return (
    <div className="detail__caller">
      <span className="detail__num selectable">{formatPhone(detail.callerNumber)}</span>
      {detail.sameCallerCount > 0 ? (
        <Badge tone="ring">{t('{0}번째 문의', detail.sameCallerCount + 1)}</Badge>
      ) : (
        <Badge>{t('첫 문의')}</Badge>
      )}
    </div>
  );
}

function Body({ detail }: { readonly detail: CallDetail }): ReactElement {
  const now = useLiveStore().now();
  const talk = talkSeconds(detail);

  return (
    <div className="detail__scroll">
      <div className="detail__status">
        <StatusBadge status={detail.status} large />
        <span className="num">
          {formatWhen(detail.startedAt, now)}
          {talk > 0 && ` · ${formatDuration(talk)}`}
        </span>
      </div>
      <IdentHero
        compact
        callId={detail.callId}
        brandName={detail.brandName}
        regionName={detail.regionName}
        district={detail.district}
      />
      <IdentSub
        regionName={detail.regionName}
        inflowSourceName={detail.inflowSourceName}
        virtualNumber={detail.virtualNumber}
      />
      <Caller detail={detail} />
      <MemoField callId={detail.callId} className="detail__memo" />
      <CallInfo detail={detail} />
      <SameCallerLink detail={detail} />
    </div>
  );
}

// 수신 기록의 오른쪽 칸: 고른 통화의 상세. 메모 · 브랜드 · 받은 사람을 여기서 바로 고친다.
export function CallDetailPane(): ReactElement {
  const store = useHistoryDetailStore();
  const { detail, failed } = useHistoryDetailState();

  if (detail !== null) {
    return (
      <>
        <Head detail={detail} />
        <Body key={detail.callId} detail={detail} />
      </>
    );
  }
  return (
    <>
      <Head detail={null} />
      {failed ? (
        <LoadFailed onRetry={store.reload} />
      ) : (
        <div className="empty">
          <Loader />
        </div>
      )}
    </>
  );
}
