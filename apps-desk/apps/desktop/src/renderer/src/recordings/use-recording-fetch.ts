import { useEffect, useState } from 'react';

import { NO_RECORDING_FETCH } from '../../../shared/recording-fetch';

import type { RecordingFetchState } from '../../../shared/recording-fetch';

// 센트릭스에 쌓인 녹음 파일을 이 PC 로 받는 일의 지금 상태.
export function useRecordingFetch(): RecordingFetchState {
  const [state, setState] = useState<RecordingFetchState>(NO_RECORDING_FETCH);

  useEffect(() => {
    let active = true;
    // 듣기부터 건다 — 묻고 답을 기다리는 사이에 바뀐 것을 놓치지 않게.
    const stop = window.desktop.onRecordingFetch((next) => {
      active = false;
      setState(next);
    });
    void window.desktop.getRecordingFetch().then(
      (current) => {
        // 그 사이에 새 소식이 왔으면 그것이 더 새롭다.
        if (active) {
          setState(current);
        }
      },
      () => undefined,
    );
    return () => {
      active = false;
      stop();
    };
  }, []);

  return state;
}
