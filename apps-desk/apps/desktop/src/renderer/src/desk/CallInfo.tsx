import {
  Badge,
  Button,
  buttonClassName,
  formatDuration,
  formatPhone,
  Icon,
  Menu,
  t,
  Tag,
} from '@desk/ui';
import { Link } from 'react-router';

import { RecordingSection } from './RecordingSection';
import { useAnsweredByChoice } from './call-edits';
import { searchPathOf, talkSeconds } from './call-format';
import { useDeskStores } from './desk-context';

import type { CallDetail } from '@desk/api';
import type { ReactElement, ReactNode } from 'react';

function pad(value: number): string {
  return String(value).padStart(2, '0');
}

// 울린 순서는 몇 초 차이로 갈리므로 초까지 적는다.
function timeWithSeconds(date: Date): string {
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
}

function answeredBy(detail: CallDetail): ReactNode {
  if (detail.answeredByName !== null) {
    return (
      <>
        {detail.answeredByName}
        {detail.answeredVia === 'MOBILE' && <Tag>{t('휴대폰')}</Tag>}
        {detail.pickedUp && <Tag>{t('당겨받음')}</Tag>}
      </>
    );
  }
  // 휴대폰으로 넘겨 받은 전화는 받았다는 것만 알고 누가 받았는지는 모른다.
  const mobile = detail.status === 'ANSWERED' && detail.answeredVia === 'MOBILE';
  return <span className="t-3">{mobile ? t('휴대폰 · 누구인지 모름') : t('없음')}</span>;
}

// 받은 사람을 무엇으로 알았는가. 받은 키폰이 그 순간에 알렸으면 그것이 가장 확실하다.
function confirmedBy(detail: CallDetail): string {
  if (detail.programAnswered) {
    return t('키폰 연결');
  }
  return detail.inboundConfirmed ? t('수신 이력') : t('마지막 울림 기준');
}

// 받은 사람이 잘못 잡혔을 때(당겨 받았거나 자리를 바꿔 앉았을 때) 바로잡는다.
function AnsweredByFix({ detail }: { readonly detail: CallDetail }): ReactElement {
  const { lookups } = useDeskStores();
  const choice = useAnsweredByChoice(detail);
  return (
    <Menu
      align="end"
      sections={choice === null ? [] : [[choice]]}
      onOpen={lookups.refresh}
      trigger={
        <Button size="s" className="dl__action" disabled={choice === null}>
          {t('고치기')}
        </Button>
      }
    />
  );
}

// 지난 통화의 정보 칸: 누가 어느 자리에서 받았는지, 어떤 순서로 울렸는지.
export function CallInfo({ detail }: { readonly detail: CallDetail }): ReactElement {
  const talk = talkSeconds(detail);
  const answered = detail.status === 'ANSWERED' ? detail.answeredPhone : null;

  return (
    <>
      <div className="section">
        <div className="section__head">
          <h3 className="section__title">{t('통화 정보')}</h3>
        </div>
        <dl className="dl">
          <dt>{t('받은 사람')}</dt>
          <dd>
            {answeredBy(detail)}
            {detail.status === 'ANSWERED' && <AnsweredByFix detail={detail} />}
          </dd>
          <dt>{t('받은 자리')}</dt>
          <dd>
            {detail.answeredPhone === null ? (
              <span className="t-3">{t('없음')}</span>
            ) : (
              <>
                {detail.answeredPhone.label}
                <span className="t-3 num">{formatPhone(detail.answeredPhone.number070)}</span>
              </>
            )}
          </dd>
          <dt>{t('통화 시간')}</dt>
          <dd className="num">
            {talk > 0 ? formatDuration(talk) : <span className="t-3">{t('없음')}</span>}
          </dd>
          <dt>{t('확인')}</dt>
          <dd className="t-2">{confirmedBy(detail)}</dd>
        </dl>
      </div>
      <div className="section">
        <div className="section__head">
          <h3 className="section__title">{t('울린 순서')}</h3>
        </div>
        <div className="timeline">
          {detail.rings.map((ring) => {
            const hit = answered !== null && answered.id === ring.phone.id;
            return (
              <div
                key={`${ring.phone.id}-${ring.rangAt.getTime()}`}
                className="timeline__item"
                data-answered={hit}
              >
                <span className="timeline__dot" />
                <div className="timeline__main">
                  <span>
                    {ring.phone.label}
                    {ring.userName !== null && ` · ${ring.userName}`}
                  </span>
                  {hit && <Badge tone="ok">{t('받음')}</Badge>}
                  <span className="timeline__time">{timeWithSeconds(ring.rangAt)}</span>
                </div>
              </div>
            );
          })}
          {/* 당겨받은 전화: 받은 자리는 울린 적이 없어 순서에 없다. 맨 끝에 따로 적는다. */}
          {detail.pickedUp && answered !== null && (
            <div className="timeline__item" data-answered="true">
              <span className="timeline__dot" />
              <div className="timeline__main">
                <span>
                  {answered.label}
                  {detail.answeredByName !== null && ` · ${detail.answeredByName}`}
                </span>
                <Badge tone="ok">{t('당겨받음')}</Badge>
                {detail.connectedAt !== null && (
                  <span className="timeline__time">{timeWithSeconds(detail.connectedAt)}</span>
                )}
              </div>
            </div>
          )}
        </div>
      </div>
      <RecordingSection
        callId={detail.callId}
        status={detail.status}
        recordings={detail.recordings}
      />
    </>
  );
}

// 같은 번호로 온 통화를 검색 화면에서 모아 보는 단추. 번호를 숨긴 전화에는 없다.
export function SameCallerLink({ detail }: { readonly detail: CallDetail }): ReactElement | null {
  if (detail.callerNumber === null) {
    return null;
  }
  return (
    <div className="section">
      <Link className={buttonClassName({ block: true })} to={searchPathOf(detail.callerNumber)}>
        <Icon name="history" size={16} />
        {t('이 번호 기록')}
        {detail.sameCallerCount > 0 && t(' {0}건', detail.sameCallerCount + 1)}
      </Link>
    </div>
  );
}
