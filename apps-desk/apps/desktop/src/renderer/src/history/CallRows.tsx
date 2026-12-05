import { toServerDate } from '@desk/api';
import {
  Badge,
  ContextMenu,
  formatDuration,
  formatMonthDay,
  formatPhone,
  formatTime,
  t,
} from '@desk/ui';
import { useNavigate } from 'react-router';

import { useProfile } from '../app/auth-context';
import { StatusBadge } from '../desk/CallParts';
import { searchPathOf, talkSeconds } from '../desk/call-format';
import { useCopy } from '../desk/use-copy';
import { KEEP_DETAIL_ATTRIBUTE } from '../layout/SplitPane';

import { useHistoryDetailState, useHistoryDetailStore, useHistoryState } from './history-context';
import { dateOf } from './history-dates';
import { useOpenInDesk } from './use-open-in-desk';

import type { CallSummary } from '@desk/api';
import type { MenuSections } from '@desk/ui';
import type { KeyboardEvent, ReactElement, ReactNode } from 'react';

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'] as const;
const COLUMN_COUNT = 9;

function none(): ReactElement {
  return <span className="t-none">-</span>;
}

function answeredBy(call: CallSummary, myId: string | null): ReactNode {
  const mobile = call.answeredVia === 'MOBILE';
  if (call.answeredByName === null) {
    // 휴대폰으로 넘겨 받은 전화는 받았다는 것만 알고 누가 받았는지는 모를 수 있다.
    return mobile ? <span className="t-3">{t('휴대폰')}</span> : none();
  }
  return (
    <>
      <span className={call.answeredByUserId === myId ? 'is-me' : undefined}>
        {call.answeredByName}
      </span>
      {mobile && (
        <>
          {' '}
          <span className="t-3">{t('휴대폰')}</span>
        </>
      )}
      {call.pickedUp && (
        <>
          {' '}
          <span className="t-3">{t('당겨받음')}</span>
        </>
      )}
    </>
  );
}

// 줄의 오른쪽 클릭 메뉴. 번호를 숨긴 전화에는 번호 복사와 이 번호 기록 검색이 없다.
function useRowMenu(call: CallSummary, onSelect: () => void, onOpen: () => void): MenuSections {
  const copy = useCopy();
  const navigate = useNavigate();
  const number = call.callerNumber;
  return [
    [
      { kind: 'item', label: t('상세 보기'), icon: 'info', onSelect },
      {
        kind: 'item',
        label: t('상담 화면에서 열기'),
        icon: 'arrow-up-right',
        hint: 'Enter',
        onSelect: onOpen,
      },
    ],
    number === null
      ? []
      : [
          {
            kind: 'item',
            label: t('번호 복사'),
            icon: 'copy',
            onSelect: () => {
              copy(number, t('번호를 복사했어요'));
            },
          },
          {
            kind: 'item',
            label: t('이 번호 기록 검색'),
            icon: 'search',
            onSelect: () => {
              void navigate(searchPathOf(number));
            },
          },
        ],
  ];
}

interface CallRowProps {
  readonly call: CallSummary;
  readonly myId: string | null;
  readonly selected: boolean;
  // Tab 으로 표에 들어올 때 초점을 받는 줄인가. 고른 줄이거나, 고른 줄이 없으면 첫 줄이다.
  readonly tabStop: boolean;
  readonly onSelect: () => void;
  readonly onOpen: () => void;
  readonly onKeyDown: (event: KeyboardEvent<HTMLTableRowElement>) => void;
}

// 통화 한 줄. 누르면 상세 칸이 열리고, 두 번 누르면 상담 화면의 탭으로 열린다.
function CallRow(props: CallRowProps): ReactElement {
  const { call, myId, selected, onSelect, onOpen } = props;
  const menu = useRowMenu(call, onSelect, onOpen);
  const talk = talkSeconds(call);
  // 떠 있는 상세 칸은 바깥을 누르면 닫힌다. 다른 줄을 누른 것은 닫지 않고 그 통화로 바꾼다.
  const keepDetail = { [KEEP_DETAIL_ATTRIBUTE]: '' };
  return (
    <ContextMenu sections={menu}>
      <tr
        {...keepDetail}
        data-call-id={call.callId}
        data-tone={call.status === 'MISSED' ? 'miss' : undefined}
        aria-selected={selected}
        tabIndex={props.tabStop ? 0 : -1}
        onClick={onSelect}
        onDoubleClick={onOpen}
        onKeyDown={props.onKeyDown}
      >
        <CallCells call={call} myId={myId} talk={talk} />
      </tr>
    </ContextMenu>
  );
}

interface CallCellsProps {
  readonly call: CallSummary;
  readonly myId: string | null;
  readonly talk: number;
}

function CallCells({ call, myId, talk }: CallCellsProps): ReactElement {
  return (
    <>
      <td className="c-time">{formatTime(call.startedAt)}</td>
      <td className="c-st">
        <StatusBadge status={call.status} />
      </td>
      <td className="c-num">
        {call.callerNumber === null ? t('표시 제한') : formatPhone(call.callerNumber)}
      </td>
      <td className="c-region">
        {call.regionName === null ? (
          none()
        ) : (
          <>
            {call.regionName}
            {call.district !== null && <small>{call.district}</small>}
          </>
        )}
      </td>
      <td className="c-brand">{call.brandName ?? <Badge tone="warn">{t('미확인')}</Badge>}</td>
      <td className="c-src">{call.inflowSourceName ?? none()}</td>
      <td className="c-who">{answeredBy(call, myId)}</td>
      <td className="c-dur">{talk > 0 ? formatDuration(talk) : none()}</td>
      {/* 표에는 메모의 첫 줄만 보인다. 마우스를 올리면 전부 보인다. */}
      <td className="c-memo" title={call.memo ?? undefined}>
        {call.memo?.split('\n')[0]}
      </td>
    </>
  );
}

interface DayRowProps {
  // 서버 달력의 날짜("2026-11-10").
  readonly day: string;
  readonly today: string;
}

// 기간으로 볼 때 날짜가 바뀌는 자리에 넣는 줄.
function DayRow({ day, today }: DayRowProps): ReactElement {
  const date = dateOf(day);
  return (
    <tr className="day-row" aria-hidden="true">
      <td colSpan={COLUMN_COUNT}>
        {formatMonthDay(date)} ({t(WEEKDAYS[date.getDay()] ?? '')}){day === today && t(' · 오늘')}
      </td>
    </tr>
  );
}

// 화살표 위아래로 옮겨 갈 줄. 고른 줄이 없으면 첫 줄이다.
function neighborOf(
  calls: readonly CallSummary[],
  selectedId: number | null,
  step: 1 | -1,
): CallSummary | undefined {
  const index = calls.findIndex((call) => call.callId === selectedId);
  return calls[index < 0 ? 0 : Math.max(0, Math.min(calls.length - 1, index + step))];
}

// 표의 본문: 통화 줄과, 기간으로 볼 때의 날짜 줄.
export function CallRows(): ReactElement {
  const { calls, range, today } = useHistoryState();
  const details = useHistoryDetailStore();
  const selectedId = useHistoryDetailState().callId;
  const openInDesk = useOpenInDesk();
  const myId = useProfile()?.id ?? null;
  const grouped = range.from !== range.to;
  const selected = calls.find((call) => call.callId === selectedId);

  // 화살표 위아래로 줄을 옮기고(초점도 따라간다), Enter 로 고른 통화를 상담 화면에서 연다.
  const onKeyDown = (event: KeyboardEvent<HTMLTableRowElement>): void => {
    if (event.altKey || event.ctrlKey || event.metaKey) {
      return;
    }
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const next = neighborOf(calls, selectedId, event.key === 'ArrowDown' ? 1 : -1);
      if (next !== undefined) {
        details.select(next.callId);
        event.currentTarget.parentElement
          ?.querySelector<HTMLElement>(`tr[data-call-id="${next.callId}"]`)
          ?.focus();
      }
    } else if (event.key === 'Enter' && selected !== undefined) {
      openInDesk(selected.callId, selected);
    }
  };

  const rows: ReactElement[] = [];
  let lastDay = '';
  for (const [index, call] of calls.entries()) {
    // 기간은 서버 달력으로 거른다. 묶는 날짜도 서버 달력을 따른다.
    const day = toServerDate(call.startedAt);
    if (grouped && day !== lastDay) {
      rows.push(<DayRow key={`day-${day}`} day={day} today={today} />);
    }
    lastDay = day;
    rows.push(
      <CallRow
        key={call.callId}
        call={call}
        myId={myId}
        selected={call.callId === selectedId}
        tabStop={selected === undefined ? index === 0 : call === selected}
        onSelect={() => {
          details.select(call.callId);
        }}
        onOpen={() => {
          openInDesk(call.callId, call);
        }}
        onKeyDown={onKeyDown}
      />,
    );
  }
  return <>{rows}</>;
}
