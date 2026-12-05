import { Button, formatPhone, t } from '@desk/ui';

import { useKeyphoneState, useKeyphoneStore } from '../keyphone/keyphone-context';
import { troubleOf } from '../keyphone/keyphone-labels';
import { seatMismatch } from '../keyphone/keyphone-state';

import { Setting } from './Setting';

import type { ReactElement } from 'react';

// 이 PC 가 내 키폰에 붙어 있는가. 끊기면 스스로 다시 붙고, 여기서 손으로도 붙인다. 배정된 키폰이 없으면 이 줄이 없다.
export function KeyphoneSetting(): ReactElement | null {
  const keyphone = useKeyphoneStore();
  const { link } = useKeyphoneState();
  const trouble = troubleOf(link);
  if (link === 'none') {
    return null;
  }
  if (trouble === null) {
    return (
      <Setting
        icon="link"
        title={t('키폰 연결')}
        description={link === 'on' ? t('연결됨') : t('연결하는 중')}
      />
    );
  }
  return (
    <Setting
      icon="link-off"
      title={t('키폰 연결')}
      description={`${trouble.short} · ${trouble.description}`}
      tone="miss"
    >
      <Button onClick={keyphone.retry}>{t('다시 연결')}</Button>
    </Setting>
  );
}

// 이 PC 의 키폰으로 기억해 둔 번호. 내게 배정된 번호와 다르면 그렇다고 적고, 자리를 정말 옮겼을 때 여기서 바꾼다.
export function PcSeatSetting(): ReactElement | null {
  const keyphone = useKeyphoneStore();
  const state = useKeyphoneState();
  const { pcSeat } = state;
  if (pcSeat === null) {
    return null;
  }
  const seat = `${pcSeat.label} · ${formatPhone(pcSeat.number070)}`;
  if (!seatMismatch(state)) {
    return <Setting icon="headset" title={t('이 PC의 키폰')} description={seat} />;
  }
  return (
    <Setting
      icon="headset"
      title={t('이 PC의 키폰')}
      description={t('{0} · 배정된 번호와 달라요', seat)}
      tone="warn"
    >
      <Button onClick={keyphone.adoptSeat}>{t('배정된 번호로 바꾸기')}</Button>
    </Setting>
  );
}
