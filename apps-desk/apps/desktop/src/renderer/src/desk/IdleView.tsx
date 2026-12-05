import { formatPhone, Icon, t } from '@desk/ui';

import { useProfile } from '../app/auth-context';

import { BookingBoard } from './BookingBoard';
import { talkSeconds } from './call-format';
import { useTodayState } from './desk-context';
import { useBookingBoard } from './use-booking-board';

import type { ReactElement } from 'react';

function Stat({
  label,
  value,
  unit,
}: {
  readonly label: string;
  readonly value: number;
  readonly unit: string;
}): ReactElement {
  return (
    <div className="stat">
      <div className="stat__label">{label}</div>
      <div className="stat__value">
        {value}
        <small>{unit}</small>
      </div>
    </div>
  );
}

// 열린 통화가 없을 때. 내 자리와 오늘 받은 전화, 상담사끼리 서로 보는 예약 수를 보인다.
export function IdleView(): ReactElement {
  const profile = useProfile();
  const { calls } = useTodayState();
  const board = useBookingBoard();
  const seat = profile?.phones[0];
  const mine = calls.filter(
    (call) => call.answeredByUserId !== null && call.answeredByUserId === profile?.id,
  );
  const talk = mine.reduce((total, call) => total + talkSeconds(call), 0);
  const missed = calls.filter((call) => call.status === 'MISSED').length;

  return (
    <div className="idle">
      <Icon name="headset" size={32} />
      <div className="idle__title">{t('대기 중')}</div>
      {seat !== undefined && (
        <div className="idle__seat">
          {seat.label} · {formatPhone(seat.number070)}
        </div>
      )}
      <div className="idle__panel">
        <div className="idle__stats">
          <Stat label={t('내가 받은 전화')} value={mine.length} unit={t('통')} />
          <Stat label={t('통화 시간')} value={Math.round(talk / 60)} unit={t('분')} />
          <Stat label={t('부재중')} value={missed} unit={t('통')} />
        </div>
        <BookingBoard board={board} myId={profile?.id} />
      </div>
    </div>
  );
}
