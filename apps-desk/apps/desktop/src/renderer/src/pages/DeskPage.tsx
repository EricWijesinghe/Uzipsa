import { t } from '@desk/ui';

import { CallTabs } from '../desk/CallTabs';
import { CallView } from '../desk/CallView';
import { IdleView } from '../desk/IdleView';
import { QuotePane } from '../desk/QuotePane';
import { TodayPane } from '../desk/TodayPane';
import { useCallTabsState } from '../desk/desk-context';
import { useDeskShortcuts } from '../desk/use-desk-shortcuts';
import { DeskPanes } from '../layout/DeskPanes';

import type { ReactElement } from 'react';

// 통화 칸: 위에 열린 통화의 탭, 아래에 앞에 나온 통화. 열린 통화가 없으면 대기 화면이다.
function CallPane(): ReactElement {
  const { tabs, activeId } = useCallTabsState();
  const active = tabs.find((tab) => tab.callId === activeId);
  return (
    <>
      <CallTabs />
      {/* 통화마다 새로 그린다. 메모 칸의 되돌리기 기록과 화면의 스크롤 자리가 다른 통화로 넘어가지 않는다. */}
      {active === undefined ? <IdleView /> : <CallView key={active.callId} tab={active} />}
    </>
  );
}

export function DeskPage(): ReactElement {
  useDeskShortcuts();
  return (
    <>
      <h1 className="sr-only">{t('상담')}</h1>
      <DeskPanes today={<TodayPane />} call={<CallPane />} quote={<QuotePane />} />
    </>
  );
}
