import {
  Badge,
  ContextMenu,
  Count,
  formatClock,
  formatTime,
  GroupHead,
  Icon,
  IconButton,
  ListRow,
  Loader,
  PaneHead,
  Segmented,
  StaticListRow,
} from '@desk/ui';
import { useState } from 'react';
import { useNavigate } from 'react-router';

import { useProfile } from '../app/auth-context';
import { useDeskPanes } from '../layout/desk-panes-context';
import { useLiveState } from '../live/live-context';
import { elapsedSeconds, isUnlocated, phaseOf } from '../live/live-data';

import { callerLabel, searchPathOf, STATUS_LOOK } from './call-format';
import { useCallTabsState, useDeskStores, useTodayState } from './desk-context';
import { useCopy } from './use-copy';
import { useServerNow } from './use-server-now';

import type { CallSummary, LiveCall } from '@desk/api';
import type { IconName, MenuEntry, MenuSections } from '@desk/ui';
import type { ReactElement, ReactNode } from 'react';

type Filter = 'all' | 'mine' | 'missed';

const EMPTY_LABELS: Readonly<Record<Filter, string>> = {
  all: '전화 없음',
  mine: '받은 전화 없음',
  missed: '부재중 없음',
};

// 줄의 오른쪽 클릭 메뉴. 탭으로 열 수 없는 줄(다른 자리에서 울리는 전화)과 번호를 숨긴 전화는 그 항목이 빠진다.
function useRowMenu(callerNumber: string | null, onOpen: (() => void) | null): MenuSections {
  const copy = useCopy();
  const navigate = useNavigate();
  const entries: MenuEntry[] = [];
  if (onOpen !== null) {
    entries.push({ kind: 'item', label: '탭으로 열기', icon: 'arrow-up-right', onSelect: onOpen });
  }
  if (callerNumber !== null) {
    entries.push(
      {
        kind: 'item',
        label: '번호 복사',
        icon: 'copy',
        onSelect: () => {
          copy(callerNumber, '번호를 복사했어요');
        },
      },
      {
        kind: 'item',
        label: '이 번호 기록 검색',
        icon: 'search',
        onSelect: () => {
          void navigate(searchPathOf(callerNumber));
        },
      },
    );
  }
  return [entries];
}

interface LiveRowProps {
  readonly call: LiveCall;
  // 내 자리에서 울린 적이 있거나 내가 받은 통화인가. 그런 통화만 탭으로 열 수 있다.
  readonly openable: boolean;
  // 지금 내 자리에 있는가. 내 자리에서 울리다 다른 자리로 간 통화는 열 수는 있어도 내 자리는 아니다.
  readonly here: boolean;
  readonly selected: boolean;
  readonly onOpen: () => void;
}

function liveLook(unlocated: boolean, talking: boolean): { tone: string; icon: IconName } {
  if (unlocated) {
    return { tone: 'warn', icon: 'alert' };
  }
  return talking ? { tone: 'ok', icon: 'phone' } : { tone: 'ring', icon: 'phone-in' };
}

// 지금 울리거나 통화 중인 전화 한 줄. 모든 상담사가 같이 본다. 다른 자리의 전화는 누를 수 없다 —
// 당겨받는 것은 키폰의 버튼으로 하고, 받으면 그 전화가 내 통화 탭으로 열린다.
function LiveRow({ call, openable, here, selected, onOpen }: LiveRowProps): ReactElement {
  const now = useServerNow();
  const menu = useRowMenu(call.callerNumber, openable ? onOpen : null);
  const talking = call.answeredAt !== null;
  // 받은 전화는 어디로 갔는지 안다.
  const unlocated = !talking && isUnlocated(call, now);
  const where = call.currentPhoneLabel ?? null;
  const look = liveLook(unlocated, talking);
  const content = {
    leading: (
      <span className={`call-row__icon call-row__icon--${look.tone}`}>
        <Icon name={look.icon} size={16} />
      </span>
    ),
    title: callerLabel(call.callerNumber),
    description: (
      <>
        {call.brandName ?? '브랜드 미확인'}
        {unlocated && (
          <>
            {' · '}
            <span className="t-warn">울리는 자리 없음</span>
          </>
        )}
        {!unlocated &&
          where !== null &&
          ` · ${[where, call.currentUserName].filter(Boolean).join(' · ')}`}
      </>
    ),
    trailing: (
      <>
        {/* 통화 중이면 받은 때부터 센다. */}
        <span className="call-row__time">
          {formatClock(elapsedSeconds(call.answeredAt ?? call.receivedAt, now))}
        </span>
        {here && <span className="call-row__who call-row__who--me">내 자리</span>}
      </>
    ),
  };
  return (
    <ContextMenu sections={menu}>
      {openable ? (
        <ListRow {...content} className="call-row" selected={selected} onClick={onOpen} />
      ) : (
        <StaticListRow {...content} className="call-row call-row--live" />
      )}
    </ContextMenu>
  );
}

interface TodayRowProps {
  readonly call: CallSummary;
  readonly mine: boolean;
  readonly selected: boolean;
  readonly onOpen: () => void;
}

function resultOf(call: CallSummary, mine: boolean): ReactNode {
  if (call.status === 'MISSED') {
    return <Badge tone="miss">부재중</Badge>;
  }
  if (call.status === 'UNKNOWN') {
    return <Badge>미확인</Badge>;
  }
  return (
    <span className={mine ? 'call-row__who call-row__who--me' : 'call-row__who'}>
      {mine ? '나' : (call.answeredByName ?? '')}
      {call.pickedUp && ' · 당겨받음'}
    </span>
  );
}

// 끝난 전화 한 줄. 누르면 그 통화가 탭으로 열린다.
function TodayRow({ call, mine, selected, onOpen }: TodayRowProps): ReactElement {
  const look = STATUS_LOOK[call.status];
  const menu = useRowMenu(call.callerNumber, onOpen);
  const where = [call.regionName, call.brandName, call.inflowSourceName].filter(Boolean);
  return (
    <ContextMenu sections={menu}>
      <ListRow
        className="call-row"
        data-tone={call.status === 'MISSED' ? 'miss' : undefined}
        selected={selected}
        onClick={onOpen}
        leading={
          <span
            className={
              look.tone === 'neutral'
                ? 'call-row__icon'
                : `call-row__icon call-row__icon--${look.tone}`
            }
          >
            <Icon name={look.icon} size={16} />
          </span>
        }
        title={callerLabel(call.callerNumber)}
        description={where.length === 0 ? '050 정보 없음' : where.join(' · ')}
        trailing={
          <>
            <span className="call-row__time">{formatTime(call.startedAt)}</span>
            {resultOf(call, mine)}
          </>
        }
      />
    </ContextMenu>
  );
}

// 왼쪽 칸: 오늘 들어온 전화. 위에는 지금 울리는 전화와 통화 중인 전화(모든 상담사의 것), 아래에는 끝난 전화.
export function TodayPane(): ReactElement {
  const { loaded, calls } = useTodayState();
  const live = useLiveState();
  const { activeId } = useCallTabsState();
  const { tabs } = useDeskStores();
  const panes = useDeskPanes();
  const myId = useProfile()?.id ?? null;
  const [filter, setFilter] = useState<Filter>('all');

  // 울리거나 통화 중인 전화는 위 묶음에만 보인다.
  const liveIds = new Set(live.calls.map((call) => call.callId));
  const myCallIds = new Set(live.cards.map((mine) => mine.card.callId));
  const hereIds = new Set(
    live.cards
      .filter((mine) => ['RINGING', 'TALKING'].includes(phaseOf(mine)))
      .map((mine) => mine.card.callId),
  );
  const ringing = live.calls.filter((call) => call.answeredAt === null);
  const talking = live.calls.filter((call) => call.answeredAt !== null);
  const ended = calls.filter((call) => !liveIds.has(call.callId));
  const missed = ended.filter((call) => call.status === 'MISSED');
  const answeredByMe = ended.filter((call) => call.answeredByUserId === myId);
  const shown = { all: ended, mine: answeredByMe, missed }[filter];
  const showLive = filter === 'all' && live.calls.length > 0;
  const liveRow = (call: LiveCall): ReactElement => (
    <LiveRow
      key={call.callId}
      call={call}
      openable={myCallIds.has(call.callId)}
      here={hereIds.has(call.callId)}
      selected={activeId === call.callId}
      onOpen={() => {
        tabs.open(call.callId);
      }}
    />
  );

  return (
    <>
      <PaneHead
        title="오늘"
        meta={`${ended.length + live.calls.length}통`}
        actions={
          panes.collapsed.today ? (
            <IconButton icon="x" label="목록 닫기" onClick={panes.close} />
          ) : undefined
        }
      />
      <div className="today__filter">
        <Segmented
          label="목록 거르기"
          size="s"
          value={filter}
          onChange={setFilter}
          options={[
            { value: 'all', label: '전체' },
            { value: 'mine', label: '내가 받은 전화' },
            { value: 'missed', label: `부재중 ${missed.length}` },
          ]}
        />
      </div>
      <div className="pane__scroll">
        {showLive && ringing.length > 0 && (
          <>
            <GroupHead>
              울리는 중
              <Count quiet value={ringing.length} label={`울리는 전화 ${ringing.length}통`} />
            </GroupHead>
            {ringing.map(liveRow)}
          </>
        )}
        {showLive && talking.length > 0 && (
          <>
            <GroupHead>
              통화 중
              <Count quiet value={talking.length} label={`통화 중인 전화 ${talking.length}통`} />
            </GroupHead>
            {talking.map(liveRow)}
          </>
        )}
        {showLive && <GroupHead>지난 전화</GroupHead>}
        {shown.map((call) => (
          <TodayRow
            key={call.callId}
            call={call}
            mine={call.answeredByUserId !== null && call.answeredByUserId === myId}
            selected={activeId === call.callId}
            onOpen={() => {
              tabs.open(call.callId, call);
            }}
          />
        ))}
        {shown.length === 0 && loaded && (
          <div className="empty">
            <div className="empty__desc">{EMPTY_LABELS[filter]}</div>
          </div>
        )}
        {!loaded && (
          <div className="empty">
            <Loader />
          </div>
        )}
      </div>
    </>
  );
}
