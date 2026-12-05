import {
  Badge,
  Button,
  Dot,
  Empty,
  formatClock,
  formatDuration,
  formatWhen,
  Icon,
  Loader,
  t,
} from '@desk/ui';

import { useLiveState, useLiveStore } from '../live/live-context';
import { elapsedSeconds, phaseOf, whereOf } from '../live/live-data';

import { CallCommands } from './CallCommands';
import { CallHistory } from './CallHistory';
import { CallInfo, SameCallerLink } from './CallInfo';
import { CallIdent, Greeting, StatusBadge, TodayLine } from './CallParts';
import { MemoSection } from './MemoSection';
import { RecordingMark } from './RecordingMark';
import { JustEndedRecording } from './RecordingSection';
import { callerLabel, greetingOf, talkSeconds } from './call-format';
import { useDeskStores } from './desk-context';
import { useServerNow } from './use-server-now';

import type { MyCard } from '../live/live-data';
import type { CallCommandsProps } from './CallCommands';
import type { CallTab } from './call-tabs-store';
import type { CallDetail } from '@desk/api';
import type { ReactElement, ReactNode } from 'react';

function Elapsed({ since }: { readonly since: Date }): ReactElement {
  const now = useServerNow();
  return <span className="cmdbar__timer">{formatClock(elapsedSeconds(since, now))}</span>;
}

// 아직 끝나지 않은 통화의 상태: 울리는 중(몇 초째 · 내 자리) · 통화 중(받은 지 몇 초) · 넘어감 · 다른 자리에서 당겨받음(어느 자리).
function OpenStatus({ mine }: { readonly mine: MyCard }): ReactElement {
  const { card } = mine;
  const { calls } = useLiveState();
  const phase = phaseOf(mine);

  if (phase === 'PASSED' || phase === 'TAKEN') {
    const where = whereOf(mine, calls);
    return (
      <>
        <Badge size="l">
          <Icon name="phone-forward" size={12} />
          {phase === 'TAKEN' ? t('다른 자리에서 당겨받음') : t('넘어감')}
        </Badge>
        {where !== null && <span>{where}</span>}
      </>
    );
  }
  // 받는 순간 시계가 0 부터 다시 돈다. 끊으면 "받음"이 된다.
  if (card.answeredAt !== null) {
    return (
      <>
        <Badge tone="ok" size="l">
          <Dot tone="ok" />
          {t('통화 중')}
        </Badge>
        <Elapsed since={card.answeredAt} />
        {card.pickedUp && <span>{t('당겨받음')}</span>}
        <RecordingMark />
      </>
    );
  }
  const ringing = calls.find((call) => call.callId === card.callId);
  return (
    <>
      <Badge tone="ring" size="l">
        <Dot tone="ring" live />
        {t('울리는 중')}
      </Badge>
      {/* 받은 시각은 우리 서버의 시계로 잰 것을 쓴다. 통화 시작 시각은 업체의 시계다. */}
      <Elapsed since={ringing?.receivedAt ?? card.startedAt} />
      {card.myPhone !== null && <span>{card.myPhone.label}</span>}
    </>
  );
}

// 울림 카드의 지금 상태. 끝난 통화는 받음(받은 사람) · 부재중 · 결과 미확인이다.
function LiveStatus({ mine }: { readonly mine: MyCard }): ReactElement {
  const { card } = mine;
  if (card.status === 'RINGING') {
    return <OpenStatus mine={mine} />;
  }
  if (card.status === 'ANSWERED') {
    const who = card.answeredVia === 'MOBILE' ? t('휴대폰') : card.answeredByName;
    return (
      <>
        <StatusBadge status="ANSWERED" large />
        {who !== null && (
          <span>
            {who}
            {card.pickedUp && t(' · 당겨받음')}
          </span>
        )}
      </>
    );
  }
  return <StatusBadge status={card.status} large />;
}

function PastStatus({ detail }: { readonly detail: CallDetail }): ReactElement {
  const now = useLiveStore().now();
  const talk = talkSeconds(detail);
  return (
    <>
      <StatusBadge status={detail.status} large />
      <span className="num">
        {formatWhen(detail.startedAt, now)}
        {talk > 0 && ` · ${formatDuration(talk)}`}
      </span>
      {detail.answeredByName !== null && (
        <span>
          {detail.answeredByName}
          {detail.answeredVia === 'MOBILE' && t(' · 휴대폰')}
          {detail.pickedUp && t(' · 당겨받음')}
        </span>
      )}
    </>
  );
}

interface FrameProps extends CallCommandsProps {
  // 명령 줄의 바탕색을 정한다. 울리는 중이면 옅은 파랑, 통화 중이면 옅은 초록이다.
  readonly status: string;
  readonly statusLine: ReactNode;
  // 왼쪽 칸에서 메모 위에 오는 것: 브랜드 · 지역 · 번호 · 인사말.
  readonly lead: ReactNode;
  readonly side: ReactNode;
}

function Frame({ status, statusLine, lead, side, call, greeting }: FrameProps): ReactElement {
  return (
    <article
      className="callview"
      data-status={status}
      aria-label={t('{0} 통화', callerLabel(call.callerNumber))}
    >
      <div className="cmdbar">
        <div className="cmdbar__status">{statusLine}</div>
        <CallCommands call={call} greeting={greeting} />
      </div>
      <div className="callview__scroll">
        <div className="callview__grid">
          <div className="callview__lead">
            {lead}
            <MemoSection callId={call.callId} />
          </div>
          <div className="callview__side">{side}</div>
        </div>
      </div>
    </article>
  );
}

function LiveCallView({ mine }: { readonly mine: MyCard }): ReactElement {
  const { card } = mine;
  const greeting = greetingOf(card.brandName, card.regionName);
  const phase = phaseOf(mine);
  return (
    <Frame
      call={card}
      greeting={greeting}
      // 다른 자리가 당겨받은 통화는 넘어간 통화와 같은 모양이다.
      status={phase === 'TAKEN' ? 'PASSED' : phase}
      statusLine={<LiveStatus mine={mine} />}
      lead={
        <>
          <CallIdent {...card} previousCalls={card.history?.previousCallCount ?? null} showFirst />
          {greeting !== null && <Greeting text={greeting} />}
          <TodayLine
            regionName={card.regionName}
            inflowSourceName={card.inflowSourceName}
            sameRegionCount={card.today.sameRegionCount}
            sameInflowSourceCount={card.today.sameInflowSourceCount}
          />
        </>
      }
      side={
        <>
          {card.status === 'ANSWERED' && <JustEndedRecording callId={card.callId} />}
          <CallHistory callerNumber={card.callerNumber} history={card.history} />
        </>
      }
    />
  );
}

function PastCallView({ detail }: { readonly detail: CallDetail }): ReactElement {
  const greeting = greetingOf(detail.brandName, detail.regionName);
  return (
    <Frame
      call={detail}
      greeting={greeting}
      status={detail.status}
      statusLine={<PastStatus detail={detail} />}
      lead={
        <>
          <CallIdent {...detail} previousCalls={detail.sameCallerCount} showFirst={false} />
          {greeting !== null && <Greeting text={greeting} />}
        </>
      }
      side={
        <>
          <CallInfo detail={detail} />
          <SameCallerLink detail={detail} />
        </>
      }
    />
  );
}

// 통화 칸의 본문: 앞에 나와 있는 탭의 통화.
export function CallView({ tab }: { readonly tab: CallTab }): ReactElement {
  const { tabs } = useDeskStores();
  if (tab.kind === 'live') {
    return <LiveCallView mine={tab.mine} />;
  }
  if (tab.detail !== null) {
    return <PastCallView detail={tab.detail} />;
  }
  return (
    <div className="idle">
      {tab.failed ? (
        <>
          <Empty icon="alert" title={t('통화를 불러오지 못했어요')} />
          <Button
            onClick={() => {
              tabs.reload(tab.callId);
            }}
          >
            {t('다시 불러오기')}
          </Button>
        </>
      ) : (
        <Loader />
      )}
    </div>
  );
}
