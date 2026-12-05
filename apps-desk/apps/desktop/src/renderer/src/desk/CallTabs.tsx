import {
  Button,
  ContextMenu,
  Count,
  Dot,
  formatPhone,
  Icon,
  IconButton,
  t,
  Tooltip,
} from '@desk/ui';

import { PANE_TOGGLE_ATTRIBUTE } from '../layout/DeskPanes';
import { useDeskPanes } from '../layout/desk-panes-context';
import { phaseOf } from '../live/live-data';

import { STATUS_LOOK } from './call-format';
import { useCallTabsState, useDeskStores, useTodayState } from './desk-context';

import type { CallTab } from './call-tabs-store';
import type { StatusTone } from '@desk/ui';
import type { KeyboardEvent, MouseEvent, ReactElement } from 'react';

interface TabLabel {
  readonly regionName: string | null;
  readonly callerNumber: string | null;
}

function labelOf(tab: CallTab): TabLabel {
  if (tab.kind === 'live') {
    return tab.mine.card;
  }
  return tab.detail ?? tab.summary ?? { regionName: null, callerNumber: null };
}

// 울림 카드의 탭 앞에 붙는 점의 색. 다른 자리로 넘어갔거나 다른 자리가 받은 통화는 색을 뺀다. 내가 통화 중이면 받음과 같은 초록이다.
function dotTone(tab: Extract<CallTab, { kind: 'live' }>): StatusTone {
  const phase = phaseOf(tab.mine);
  if (phase === 'PASSED' || phase === 'TAKEN') {
    return 'neutral';
  }
  return phase === 'TALKING' ? 'ok' : STATUS_LOOK[phase].tone;
}

interface CallTabItemProps {
  readonly tab: CallTab;
  readonly selected: boolean;
  readonly onSelect: () => void;
  readonly onClose: () => void;
  // 이 탭만 남기고 닫는다. 탭이 하나뿐이면 null 이다.
  readonly onCloseOthers: (() => void) | null;
}

function CallTabItem(props: CallTabItemProps): ReactElement {
  const { tab, selected, onSelect, onClose, onCloseOthers } = props;
  const { regionName, callerNumber } = labelOf(tab);
  const number = callerNumber === null ? t('번호 표시 제한') : formatPhone(callerNumber);
  const ringing = tab.kind === 'live' && phaseOf(tab.mine) === 'RINGING';

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    if (event.target === event.currentTarget && (event.key === 'Enter' || event.key === ' ')) {
      event.preventDefault();
      onSelect();
    }
  };
  // 가운데 단추(휠)로 누르면 닫는다.
  const onAuxClick = (event: MouseEvent<HTMLDivElement>): void => {
    if (event.button === 1) {
      onClose();
    }
  };

  return (
    <ContextMenu
      sections={[
        [
          { kind: 'item', label: t('닫기'), icon: 'x', hint: 'Ctrl+W', onSelect: onClose },
          {
            kind: 'item',
            label: t('다른 탭 닫기'),
            disabled: onCloseOthers === null,
            onSelect: () => {
              onCloseOthers?.();
            },
          },
        ],
      ]}
    >
      <div
        className="calltab"
        role="tab"
        tabIndex={0}
        aria-selected={selected}
        title={number}
        onClick={onSelect}
        onKeyDown={onKeyDown}
        onAuxClick={onAuxClick}
      >
        {tab.kind === 'past' ? (
          <span className="calltab__icon">
            <Icon name="history" size={14} />
          </span>
        ) : (
          <Dot tone={dotTone(tab)} live={ringing} />
        )}
        <span className="calltab__label">
          {regionName ?? t('지역 모름')}
          <small>{callerNumber === null ? t('표시 제한') : number.slice(-4)}</small>
        </span>
        <IconButton
          icon="x"
          size="s"
          label={t('탭 닫기')}
          shortcut="Ctrl+W"
          onClick={(event) => {
            event.stopPropagation();
            onClose();
          }}
        />
      </div>
    </ContextMenu>
  );
}

// 통화 칸 위쪽 줄: 열린 통화의 탭. 창이 좁아 옆 칸이 접혀 있으면 여는 단추가 양 끝에 붙는다.
export function CallTabs(): ReactElement | null {
  const { collapsed, open, toggle } = useDeskPanes();
  const { tabs, activeId } = useCallTabsState();
  const { tabs: store } = useDeskStores();
  const missed = useTodayState().calls.filter((call) => call.status === 'MISSED').length;
  if (tabs.length === 0 && !collapsed.today && !collapsed.quote) {
    return null;
  }
  const toggleProps = { [PANE_TOGGLE_ATTRIBUTE]: '' };

  return (
    <div className="calltabs">
      {collapsed.today && (
        <div className="calltabs__tools">
          <Tooltip label={t('오늘 들어온 전화')}>
            <Button
              {...toggleProps}
              variant="subtle"
              size="s"
              aria-pressed={open === 'today'}
              onClick={() => {
                toggle('today');
              }}
            >
              <Icon name="panel-left" size={14} />
              {t('오늘')}
              {missed > 0 && <Count value={missed} label={t('부재중 {0}통', missed)} />}
            </Button>
          </Tooltip>
        </div>
      )}
      <div className="calltabs__list" role="tablist" aria-label={t('열린 통화')}>
        {tabs.map((tab) => (
          <CallTabItem
            key={tab.callId}
            tab={tab}
            selected={tab.callId === activeId}
            onSelect={() => {
              store.select(tab.callId);
            }}
            onClose={() => {
              store.close(tab.callId);
            }}
            onCloseOthers={
              tabs.length < 2
                ? null
                : () => {
                    store.closeOthers(tab.callId);
                  }
            }
          />
        ))}
      </div>
      {collapsed.quote && (
        <div className="calltabs__tools">
          <Tooltip label={t('견적')}>
            <Button
              {...toggleProps}
              variant="subtle"
              size="s"
              aria-pressed={open === 'quote'}
              onClick={() => {
                toggle('quote');
              }}
            >
              <Icon name="panel-right" size={14} />
              {t('견적')}
            </Button>
          </Tooltip>
        </div>
      )}
    </div>
  );
}
