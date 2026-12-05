import {
  Badge,
  Button,
  Dot,
  formatClock,
  formatPhone,
  formatWhen,
  Icon,
  t,
  Tooltip,
} from '@desk/ui';

import type { PopupCallStatus, PopupCard, PopupLastCall } from '../../../shared/popup';
import type { ReactElement } from 'react';

// 지난 통화 한 건의 결과.
const RESULT_LABELS: Readonly<Record<PopupCallStatus, string>> = {
  RINGING: '울리는 중',
  PASSED: '넘어감',
  TALKING: '통화 중',
  TAKEN: '다른 자리에서 당겨받음',
  ANSWERED: '받음',
  MISSED: '부재중',
  UNKNOWN: '결과 미확인',
};

// 창의 닫기 단추와 같은 가는 X.
function CloseButton({ onClose }: { readonly onClose: () => void }): ReactElement {
  return (
    <Tooltip label={t('닫기')}>
      <button
        type="button"
        className="popup__close"
        aria-label={t('알림창 닫기')}
        onClick={onClose}
      >
        <svg viewBox="0 0 10 10" fill="none" stroke="currentColor" strokeWidth="1">
          <path d="M.5.5l9 9M9.5.5l-9 9" />
        </svg>
      </button>
    </Tooltip>
  );
}

function detailed(label: string, detail: string | null): string {
  return detail === null ? label : `${label} · ${detail}`;
}

interface StatusProps {
  readonly card: PopupCard;
  // 서버 시각으로 센 지금.
  readonly now: number;
}

function Status({ card, now }: StatusProps): ReactElement {
  if (card.status === 'RINGING') {
    return (
      <>
        <Dot tone="ring" live />
        <span>{t('울리는 중')}</span>
        <span className="num">{formatClock((now - card.ringingSince) / 1000)}</span>
      </>
    );
  }
  if (card.status === 'PASSED' || card.status === 'TAKEN') {
    return (
      <>
        <Icon name="phone-forward" size={14} />
        <span>{detailed(t(RESULT_LABELS[card.status]), card.statusDetail)}</span>
      </>
    );
  }
  // 받는 순간 시계가 0 부터 다시 돈다. 내가 당겨받은 전화도 여기다.
  if (card.status === 'TALKING') {
    return (
      <>
        <Dot tone="ok" />
        <span>{card.pickedUp ? t('당겨받음 · 통화 중') : t('통화 중')}</span>
        {card.talkingSince !== null && (
          <span className="num">{formatClock((now - card.talkingSince) / 1000)}</span>
        )}
      </>
    );
  }
  if (card.status === 'ANSWERED') {
    return (
      <>
        <Icon name="check" size={14} />
        <span>{detailed(t('받음'), card.statusDetail)}</span>
      </>
    );
  }
  return (
    <>
      <Icon name={card.status === 'MISSED' ? 'phone-missed' : 'clock'} size={14} />
      <span>{t(RESULT_LABELS[card.status])}</span>
    </>
  );
}

function LastCall({
  call,
  now,
}: {
  readonly call: PopupLastCall;
  readonly now: number;
}): ReactElement {
  return (
    <div className="popup__last">
      <div className="popup__last-top">
        <b>{formatWhen(new Date(call.startedAt), new Date(now))}</b>
        <span>{t(RESULT_LABELS[call.status])}</span>
        {call.answeredByName !== null && <span>{call.answeredByName}</span>}
      </div>
      {call.memo !== null && <p className="popup__memo">{call.memo}</p>}
    </div>
  );
}

export interface PopupCardViewProps extends StatusProps {
  // 닫는 중이다. 사라지는 움직임이 끝나면 없어진다.
  readonly leaving: boolean;
  readonly onOpen: () => void;
  readonly onClose: () => void;
}

// 통화 한 장. 받는 순간 먼저 읽혀야 하는 것은 브랜드와 지역이다.
export function PopupCardView(props: PopupCardViewProps): ReactElement {
  const { card, now } = props;
  const title = [card.brandName, card.regionName].filter(Boolean).join(' ');

  return (
    <div
      className="popup"
      role="alertdialog"
      aria-label={title === '' ? t('전화') : title}
      // 다른 자리가 당겨받은 통화는 넘어간 통화와 같은 모양이다.
      data-status={card.status === 'TAKEN' ? 'PASSED' : card.status}
      data-leaving={props.leaving ? 'true' : undefined}
    >
      <div className="popup__head">
        <span className="appicon" aria-hidden="true">
          <Icon name="phone" size={10} />
        </span>
        <Status card={card} now={now} />
        {card.seat !== null && <span className="popup__seat">· {card.seat}</span>}
        <CloseButton onClose={props.onClose} />
      </div>
      <button
        type="button"
        className="popup__body"
        aria-label={t('상담 화면에서 열기')}
        onClick={props.onOpen}
      >
        <div className="popup__hero">
          {card.brandName === null ? (
            <span className="popup__brand popup__brand--none">{t('브랜드 미확인')}</span>
          ) : (
            <span className="popup__brand">{card.brandName}</span>
          )}
          {card.regionName === null ? (
            <span className="popup__region popup__region--none">{t('지역 모름')}</span>
          ) : (
            <>
              <span className="popup__region">{card.regionName}</span>
              {card.district !== null && <span className="popup__district">{card.district}</span>}
            </>
          )}
        </div>
        <div className="popup__sub">
          {(card.inflowSourceName !== null || card.regionName !== null) && (
            <>
              <span>{card.inflowSourceName ?? t('유입 경로 없음')}</span>
              <i aria-hidden="true" />
            </>
          )}
          {card.virtualNumber !== null && (
            <span className="popup__vn">{formatPhone(card.virtualNumber)}</span>
          )}
        </div>
        <div className="popup__caller">
          {card.callerNumber === null ? (
            <span className="popup__hidden">{t('발신번호 표시 제한')}</span>
          ) : (
            <>
              <span className="popup__num">{formatPhone(card.callerNumber)}</span>
              {card.previousCallCount > 0 ? (
                <Badge tone="ring">{t('{0}번째 문의', card.previousCallCount + 1)}</Badge>
              ) : (
                <Badge>{t('첫 문의')}</Badge>
              )}
            </>
          )}
        </div>
        {card.lastCall !== null && <LastCall call={card.lastCall} now={now} />}
      </button>
    </div>
  );
}

export interface ConnectionCardProps {
  readonly leaving: boolean;
  readonly onRetry: () => void;
  readonly onClose: () => void;
}

// 상담 창이 숨어 있는 동안 서버 연결이 끊겼다고 알리는 한 줄. 다시 붙으면 스스로 사라진다.
export function ConnectionCard({ leaving, onRetry, onClose }: ConnectionCardProps): ReactElement {
  return (
    <div className="popup popup--conn" role="alert" data-leaving={leaving ? 'true' : undefined}>
      <Icon name="link-off" size={16} />
      <span className="popup__conn-title">{t('서버 연결 끊김')}</span>
      <Button size="s" onClick={onRetry}>
        {t('다시 연결')}
      </Button>
      <CloseButton onClose={onClose} />
    </div>
  );
}
