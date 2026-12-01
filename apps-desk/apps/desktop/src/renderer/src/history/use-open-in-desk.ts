import { useCallback } from 'react';
import { useNavigate } from 'react-router';

import { useDeskStores } from '../desk/desk-context';
import { DESK_PATH } from '../shell/pages';

import type { CallSummary } from '@desk/api';

// 통화를 상담 화면의 탭으로 열고 그 화면으로 간다. summary 는 목록에서 골랐을 때의 그 줄이다.
export function useOpenInDesk(): (callId: number, summary?: CallSummary) => void {
  const { tabs } = useDeskStores();
  const navigate = useNavigate();
  return useCallback(
    (callId, summary) => {
      tabs.open(callId, summary ?? null);
      void navigate(DESK_PATH);
    },
    [tabs, navigate],
  );
}
