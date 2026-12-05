import { t } from '@desk/ui';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';

import { CONNECTION_CARD } from '../../../shared/popup';

import { ConnectionCard, PopupCardView } from './PopupCard';

import type { PopupBridge, PopupDismissTarget, PopupState } from '../../../shared/popup';
import type { ReactElement } from 'react';

// 한 번에 보이는 통화 카드 수. 넘는 것은 "전화 N통 더" 한 줄로 접는다.
export const MAX_VISIBLE = 3;
// 닫을 때 사라지는 움직임의 길이. 끝난 뒤에 닫았다고 알린다.
export const LEAVE_MS = 180;

const NOTHING: PopupState = { cards: [], clockOffsetMs: 0, offline: false };

// main 이 넘겨주는 "지금 보일 것". 뜨자마자 한 번 받고, 그 뒤로는 바뀔 때마다 받는다.
function usePopupState(bridge: PopupBridge): PopupState {
  const [state, setState] = useState(NOTHING);

  useEffect(() => {
    // 처음 것을 묻는 사이에 바뀐 것이 먼저 오면, 늦게 온 답으로 덮지 않는다.
    let pushed = false;
    const stop = bridge.onState((next) => {
      pushed = true;
      setState(next);
    });
    void bridge.getState().then(
      (first) => {
        if (!pushed) {
          setState(first);
        }
      },
      () => undefined,
    );
    return stop;
  }, [bridge]);

  return state;
}

// 초가 넘어갔는지 이 간격으로 본다. 1초마다 보면 타이머가 조금 밀렸을 때 한 초를 건너뛴다.
const TICK_MS = 250;

function ticking(listener: () => void): () => void {
  const timer = setInterval(listener, TICK_MS);
  return () => {
    clearInterval(timer);
  };
}

function still(): () => void {
  return () => undefined;
}

function pcSeconds(): number {
  return Math.floor(Date.now() / 1000);
}

// 서버 시각으로 센 지금(초 단위). 울리는 통화가 있는 동안만 초가 넘어갈 때마다 다시 그린다(몇 초째 울리는지).
function useServerNow(clockOffsetMs: number, running: boolean): number {
  const seconds = useSyncExternalStore(running ? ticking : still, pcSeconds);
  return seconds * 1000 + clockOffsetMs;
}

// 카드 묶음의 높이를 main 에 알린다. main 은 그만큼 창을 키우고, 0 이면 창을 숨긴다.
function useReportedHeight(bridge: PopupBridge): (stack: HTMLElement | null) => void {
  const observerRef = useRef<ResizeObserver | null>(null);
  return (stack) => {
    observerRef.current?.disconnect();
    observerRef.current = null;
    if (stack === null) {
      return;
    }
    const observer = new ResizeObserver(() => {
      bridge.resize(stack.getBoundingClientRect().height);
    });
    observer.observe(stack);
    observerRef.current = observer;
  };
}

// 창은 카드보다 크다(그림자 자리). 마우스가 카드 위에 있을 때만 누를 수 있게 하고,
// 빈 자리를 누른 것은 아래에 있는 다른 프로그램으로 지나가게 한다.
function useHoverReport(bridge: PopupBridge): void {
  useEffect(() => {
    let inside = false;
    const report = (next: boolean): void => {
      if (next !== inside) {
        inside = next;
        bridge.setHover(next);
      }
    };
    const onMove = (event: MouseEvent): void => {
      report(
        event.target instanceof Element && event.target.closest('.popup, .popups__more') !== null,
      );
    };
    const onLeave = (): void => {
      report(false);
    };
    document.addEventListener('mousemove', onMove);
    document.documentElement.addEventListener('mouseleave', onLeave);
    return () => {
      document.removeEventListener('mousemove', onMove);
      document.documentElement.removeEventListener('mouseleave', onLeave);
    };
  }, [bridge]);
}

// 닫기를 누른 카드는 사라지는 움직임을 다 보인 뒤에 닫았다고 알린다.
function useLeaving(bridge: PopupBridge): {
  readonly isLeaving: (target: PopupDismissTarget) => boolean;
  readonly dismiss: (target: PopupDismissTarget) => void;
} {
  const [leaving, setLeaving] = useState<readonly PopupDismissTarget[]>([]);
  return {
    isLeaving: (target) => leaving.includes(target),
    dismiss: (target) => {
      // 사라지는 중에 또 눌러도 한 번만 알린다.
      if (leaving.includes(target)) {
        return;
      }
      setLeaving((current) => [...current, target]);
      setTimeout(() => {
        bridge.dismiss(target);
        setLeaving((current) => current.filter((each) => each !== target));
      }, LEAVE_MS);
    },
  };
}

// 울림 알림창의 화면: 통화 카드 묶음.
export function PopupApp({ bridge }: { readonly bridge: PopupBridge }): ReactElement {
  const state = usePopupState(bridge);
  // 시계가 도는 카드(울리는 중 · 통화 중)가 있을 때만 초마다 다시 그린다.
  const clockRunning = state.cards.some(
    (card) => card.status === 'RINGING' || card.status === 'TALKING',
  );
  const now = useServerNow(state.clockOffsetMs, clockRunning);
  const stackRef = useReportedHeight(bridge);
  const { isLeaving, dismiss } = useLeaving(bridge);
  useHoverReport(bridge);

  const visible = state.cards.slice(-MAX_VISIBLE);
  const hidden = state.cards.length - visible.length;

  return (
    <div className="popups" ref={stackRef} aria-label={t('울림 알림창')}>
      {hidden > 0 && (
        <button
          type="button"
          className="popups__more"
          onClick={() => {
            bridge.open(null);
          }}
        >
          {t('전화 {0}통 더', hidden)}
        </button>
      )}
      {visible.map((card) => (
        <PopupCardView
          key={card.callId}
          card={card}
          now={now}
          leaving={isLeaving(card.callId)}
          onOpen={() => {
            bridge.open(card.callId);
          }}
          onClose={() => {
            dismiss(card.callId);
          }}
        />
      ))}
      {state.offline && (
        <ConnectionCard
          leaving={isLeaving(CONNECTION_CARD)}
          onRetry={bridge.retry}
          onClose={() => {
            dismiss(CONNECTION_CARD);
          }}
        />
      )}
    </div>
  );
}
