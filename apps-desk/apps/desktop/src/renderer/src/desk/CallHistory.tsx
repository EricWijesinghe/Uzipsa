import { Button, buttonClassName, formatWhen, t } from '@desk/ui';
import { useState } from 'react';
import { Link } from 'react-router';

import { useLiveStore } from '../live/live-context';

import { StatusBadge } from './CallParts';
import { searchPathOf } from './call-format';

import type { CallCard, PreviousCall } from '@desk/api';
import type { ReactElement, ReactNode } from 'react';

// 이보다 긴 메모는 네 줄만 보이고 "더 보기"로 편다.
const LONG_MEMO = 120;

function HistoryMemo({ memo }: { readonly memo: string }): ReactElement {
  const [expanded, setExpanded] = useState(false);
  const clamped = memo.length > LONG_MEMO && !expanded;
  return (
    <>
      <p
        className={
          clamped ? 'history__memo history__memo--clamp selectable' : 'history__memo selectable'
        }
      >
        {memo}
      </p>
      {clamped && (
        <Button
          variant="accentText"
          size="s"
          className="history__expand"
          onClick={() => {
            setExpanded(true);
          }}
        >
          {t('더 보기')}
        </Button>
      )}
    </>
  );
}

function HistoryItem({ call }: { readonly call: PreviousCall }): ReactElement {
  const now = useLiveStore().now();
  const region = [call.regionName, call.district].filter(Boolean).join(' ');
  const where = [call.brandName, region, call.inflowSourceName].filter(Boolean).join(' · ');
  return (
    <article className="history__item">
      <div className="history__top">
        <span className="history__when">{formatWhen(call.startedAt, now)}</span>
        <StatusBadge status={call.status} />
        {call.answeredByName !== null && (
          <span className="history__who">{call.answeredByName}</span>
        )}
      </div>
      {where !== '' && <div className="history__where">{where}</div>}
      {call.memo === null ? (
        <p className="history__none">{t('메모 없음')}</p>
      ) : (
        <HistoryMemo memo={call.memo} />
      )}
    </article>
  );
}

function Section({
  head,
  children,
}: {
  readonly head?: ReactNode;
  readonly children: ReactNode;
}): ReactElement {
  return (
    <div className="section">
      <div className="section__head">
        <h3 className="section__title">{t('지난 상담')}</h3>
        {head}
      </div>
      {children}
    </div>
  );
}

export interface CallHistoryProps {
  readonly callerNumber: string | null;
  // 번호를 숨긴 전화는 이전 통화를 알 수 없어서 null 이다.
  readonly history: CallCard['history'];
}

// 울림 카드의 오른쪽 칸: 같은 번호의 지난 상담. 이어서 상담하려면 본문이 필요해서 메모를 그대로 보인다.
export function CallHistory({ callerNumber, history }: CallHistoryProps): ReactElement {
  if (history === null || callerNumber === null) {
    return (
      <Section>
        <p className="history__none">{t('번호 표시 제한')}</p>
      </Section>
    );
  }
  if (history.previousCallCount === 0) {
    return (
      <Section>
        <p className="history__none">{t('없음')}</p>
      </Section>
    );
  }
  return (
    <Section
      head={
        <>
          <span className="pane-head__meta">{t('{0}건', history.previousCallCount)}</span>
          <Link
            className={buttonClassName({ variant: 'accentText', size: 's' }, 'history__all')}
            to={searchPathOf(callerNumber)}
          >
            {t('모두 보기')}
          </Link>
        </>
      }
    >
      <div className="history">
        {history.recent.map((call) => (
          <HistoryItem key={call.callId} call={call} />
        ))}
      </div>
    </Section>
  );
}
