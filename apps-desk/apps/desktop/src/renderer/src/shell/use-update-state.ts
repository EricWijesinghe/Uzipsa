import { useEffect, useState } from 'react';

import { NO_UPDATE } from '../../../shared/update';

import type { UpdateState } from '../../../shared/update';

// 자동 업데이트의 지금 상태. 새 버전을 받는 중인지, 다 받아 다시 시작만 남았는지.
export function useUpdateState(): UpdateState {
  const [state, setState] = useState<UpdateState>(NO_UPDATE);

  useEffect(() => {
    let active = true;
    // 듣기부터 건다 — 묻고 답을 기다리는 사이에 바뀐 것을 놓치지 않게.
    const stop = window.desktop.onUpdateState((next) => {
      active = false;
      setState(next);
    });
    void window.desktop.getUpdateState().then(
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
