import { Icon, t, Tooltip } from '@desk/ui';

import { useKeyphoneState } from '../keyphone/keyphone-context';

import type { ReactElement } from 'react';

// 내가 통화 중일 때 녹음이 되고 있는지. 녹음은 빠지면 안 되므로, 안 될 때는 까닭과 함께 드러낸다.
// 시작됐는지 아직 듣지 못한 동안과, 이 프로그램이 받는 순간을 보지 못한 통화에는 아무것도 적지 않는다.
export function RecordingMark(): ReactElement | null {
  const { link, recording } = useKeyphoneState();
  if (recording === 'on') {
    return (
      <span className="rec" role="status">
        <i aria-hidden="true" />
        {t('녹음 중')}
      </span>
    );
  }
  if (recording === 'failed') {
    return (
      <Tooltip
        label={
          link === 'on' ? t('녹음을 시작하지 못했어요') : t('키폰 연결이 끊겨 녹음하지 못해요')
        }
      >
        <span className="rec rec--off" role="alert">
          <Icon name="alert" size={12} />
          {t('녹음 안 됨')}
        </span>
      </Tooltip>
    );
  }
  return null;
}
