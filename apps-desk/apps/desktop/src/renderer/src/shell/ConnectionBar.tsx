import { Button, formatPhone, InfoBar, t } from '@desk/ui';

import type { KeyphoneTrouble } from '../keyphone/keyphone-labels';
import type { PcSeat } from '../keyphone/pc-seat';
import type { RecordingFetchTrouble } from '../recordings/recording-fetch-labels';
import type { ReactElement } from 'react';

export interface ConnectionBarProps {
  readonly status: 'reconnecting' | 'offline';
  readonly onRetry: () => void;
}

// 서버와 끊겨 있을 때 일하는 영역 맨 위에 붙는 정보 막대.
// 다시 붙는 것은 스스로 한다. 한참 못 붙었을 때만 단추를 보인다.
export function ConnectionBar({ status, onRetry }: ConnectionBarProps): ReactElement {
  return (
    <div className="conn-slot">
      {status === 'offline' ? (
        <InfoBar
          tone="miss"
          icon="link-off"
          title={t('서버 연결 끊김')}
          actions={
            <Button size="s" onClick={onRetry}>
              {t('다시 연결')}
            </Button>
          }
        >
          {t('울림이 오지 않아요')}
        </InfoBar>
      ) : (
        <InfoBar tone="warn" icon="refresh" title={t('다시 연결하는 중')} />
      )}
    </div>
  );
}

export interface KeyphoneBarProps {
  readonly trouble: KeyphoneTrouble;
  readonly onRetry: () => void;
}

// 서버는 붙어 있는데 내 키폰에 붙지 못했을 때의 정보 막대. 전화 알림은 오지만 통화 중 표시와 녹음이 안 된다 —
// 녹음이 빠지면 안 되므로 크게 알린다.
export function KeyphoneBar({ trouble, onRetry }: KeyphoneBarProps): ReactElement {
  return (
    <div className="conn-slot">
      <InfoBar
        tone="miss"
        icon="link-off"
        title={trouble.title}
        actions={
          <Button size="s" onClick={onRetry}>
            {t('다시 연결')}
          </Button>
        }
      >
        {trouble.description}
      </InfoBar>
    </div>
  );
}

export interface RecordingFetchBarProps {
  readonly trouble: RecordingFetchTrouble;
  readonly onResume: () => void;
}

// 키폰에는 붙었는데 녹음 파일을 이 PC 로 받지 못하고 있을 때의 정보 막대. 녹음은 되고 있어도 파일이 남지 않는다 —
// 녹취가 빠지면 안 되므로 크게 알린다.
export function RecordingFetchBar({ trouble, onResume }: RecordingFetchBarProps): ReactElement {
  return (
    <div className="conn-slot">
      <InfoBar
        tone="miss"
        icon="alert"
        title={trouble.title}
        actions={
          trouble.action === null ? undefined : (
            <Button size="s" onClick={onResume}>
              {trouble.action}
            </Button>
          )
        }
      >
        {trouble.description}
      </InfoBar>
    </div>
  );
}

export interface SeatBarProps {
  readonly pcSeat: PcSeat;
  readonly mySeat: PcSeat;
}

function seatText(seat: PcSeat): string {
  return `${seat.label} (${formatPhone(seat.number070)})`;
}

// 이 PC 의 키폰과 내게 배정된 번호가 다를 때의 경고. 막지는 않는다 — 알림창은 배정된 번호를 따라가므로
// 눈앞의 전화가 울려도 뜨지 않는다는 것을 알린다. 바꾸는 것은 설정에서 한다.
export function SeatBar({ pcSeat, mySeat }: SeatBarProps): ReactElement {
  return (
    <div className="conn-slot">
      <InfoBar tone="warn" icon="alert" title={t('배정된 번호와 이 PC의 키폰 번호가 달라요')}>
        {t('이 PC: {0} · 배정: {1}', seatText(pcSeat), seatText(mySeat))}
      </InfoBar>
    </div>
  );
}

export interface UpdateBarProps {
  readonly version: string;
  readonly onRestart: () => void;
}

// 새 버전을 다 받아 두었다. 적용은 상담사가 고른 때에 한다 — 통화 중에 프로그램이 저절로 다시 뜨면 안 된다.
export function UpdateBar({ version, onRestart }: UpdateBarProps): ReactElement {
  return (
    <div className="conn-slot">
      <InfoBar
        icon="download"
        title={t('새 버전 {0} 준비됨', version)}
        actions={
          <Button size="s" onClick={onRestart}>
            {t('다시 시작')}
          </Button>
        }
      >
        {t('다시 시작하면 적용돼요')}
      </InfoBar>
    </div>
  );
}
