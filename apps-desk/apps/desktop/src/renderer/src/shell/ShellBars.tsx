import { useKeyphoneState, useKeyphoneStore } from '../keyphone/keyphone-context';
import { troubleOf } from '../keyphone/keyphone-labels';
import { seatMismatch } from '../keyphone/keyphone-state';
import { useLiveState, useLiveStore } from '../live/live-context';
import { recordingFetchTrouble } from '../recordings/recording-fetch-labels';
import { useRecordingFetch } from '../recordings/use-recording-fetch';

import { ConnectionBar, KeyphoneBar, RecordingFetchBar, SeatBar, UpdateBar } from './ConnectionBar';
import { useUpdateState } from './use-update-state';

import type { ReactElement } from 'react';

// 일하는 영역 맨 위의 정보 막대. 한 번에 하나만 보인다 — 급한 것부터:
// 서버와 끊김 → 키폰에 붙지 못함 → 녹음 파일을 받지 못함 → 이 PC 의 키폰과 배정된 번호가 다름 → 새 버전이 준비됨.
export function ShellBars(): ReactElement | null {
  const live = useLiveStore();
  const { connection } = useLiveState();
  const keyphone = useKeyphoneStore();
  const keyphoneState = useKeyphoneState();
  const update = useUpdateState();
  const fetchTrouble = recordingFetchTrouble(useRecordingFetch());

  if (connection === 'reconnecting' || connection === 'offline') {
    return <ConnectionBar status={connection} onRetry={live.retry} />;
  }
  const trouble = troubleOf(keyphoneState.link);
  if (trouble !== null) {
    return <KeyphoneBar trouble={trouble} onRetry={keyphone.retry} />;
  }
  if (fetchTrouble !== null) {
    return (
      <RecordingFetchBar
        trouble={fetchTrouble}
        onResume={() => {
          window.desktop.resumeRecordingFetch();
        }}
      />
    );
  }
  const { pcSeat, mySeat } = keyphoneState;
  if (seatMismatch(keyphoneState) && pcSeat !== null && mySeat !== null) {
    return <SeatBar pcSeat={pcSeat} mySeat={mySeat} />;
  }
  if (update.phase === 'ready') {
    return (
      <UpdateBar
        version={update.version}
        onRestart={() => {
          window.desktop.installUpdate();
        }}
      />
    );
  }
  return null;
}
