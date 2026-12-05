import {
  formatDuration,
  formatPhone,
  formatWhen,
  IconButton,
  t,
  Textarea,
  Tooltip,
} from '@desk/ui';
import { useEffect, useRef, useState } from 'react';

import { StatusBadge } from '../desk/CallParts';
import { MemoMeta } from '../desk/MemoSection';
import { talkSeconds } from '../desk/call-format';
import { useDeskStores, useMemoState } from '../desk/desk-context';
import { MEMO_MAX_LENGTH } from '../desk/memo-store';
import { useCopy } from '../desk/use-copy';
import { useOpenInDesk } from '../history/use-open-in-desk';
import { useSyncedNow } from '../live/use-synced-now';

import { Marked } from './Marked';
import { useSearchState, useSearchStore } from './search-context';

import type { CallerGroup, CallSummary } from '@desk/api';
import type { KeyboardEvent, ReactElement } from 'react';

interface MemoTextProps {
  readonly memo: string;
  readonly query: string;
  readonly onEdit: () => void;
}

// 메모의 글. 누르면 그 자리에서 고친다. 글자를 끌어 고르는 중이면 고치기로 넘어가지 않는다.
function MemoText({ memo, query, onEdit }: MemoTextProps): ReactElement {
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      onEdit();
    }
  };
  return (
    <Tooltip label={t('눌러서 고치기')} hoverOnly>
      <div
        role="button"
        tabIndex={0}
        className={
          memo === ''
            ? 'thread__memo-text selectable thread__memo-text--none'
            : 'thread__memo-text selectable'
        }
        onClick={() => {
          if ((window.getSelection()?.toString() ?? '') === '') {
            onEdit();
          }
        }}
        onKeyDown={onKeyDown}
      >
        {memo === '' ? t('메모 없음') : <Marked text={memo} query={query} />}
      </div>
    </Tooltip>
  );
}

interface MemoEditorProps {
  readonly callId: number;
  // 칸에서 나왔다. 그때의 글을 넘긴다.
  readonly onDone: (text: string) => void;
}

// 메모를 고치는 칸. 입력하는 대로 저장하고(상담 화면과 같은 저장소), 칸에서 나오면 다시 글로 돌아간다.
function MemoEditor({ callId, onDone }: MemoEditorProps): ReactElement {
  const { memos } = useDeskStores();
  const memo = useMemoState(callId);
  const fieldRef = useRef<HTMLTextAreaElement>(null);

  // 열리면 글 끝에 커서를 둔다.
  useEffect(() => {
    const field = fieldRef.current;
    if (field !== null) {
      field.focus();
      field.setSelectionRange(field.value.length, field.value.length);
    }
  }, []);

  return (
    <>
      <Textarea
        ref={fieldRef}
        aria-label={t('메모')}
        maxLength={MEMO_MAX_LENGTH}
        spellCheck={false}
        value={memo.text}
        onChange={(event) => {
          memos.edit(callId, event.target.value);
        }}
        onBlur={() => {
          memos.flush(callId);
          onDone(memo.text);
        }}
        onKeyDown={(event) => {
          // Esc 는 고치기만 끝낸다. 오른쪽 칸까지 닫히지 않게 여기서 멈춘다.
          if (event.key === 'Escape') {
            event.stopPropagation();
            event.currentTarget.blur();
          }
        }}
      />
      {/* 손대기 전에는 적을 것이 없다. 빈 줄이 자리를 차지하지 않게 그리지 않는다. */}
      {memo.status !== 'idle' && (
        <div className="thread__edit-state">
          <MemoMeta memo={memo} />
        </div>
      )}
    </>
  );
}

interface ThreadItemProps {
  readonly call: CallSummary;
  readonly query: string;
  // 서버 시각으로 본 지금.
  readonly now: Date;
}

// 통화 한 건: 언제 · 결과 · 받은 사람 · 통화 시간, 브랜드 · 지역 · 유입 경로, 메모.
function ThreadItem({ call, query, now }: ThreadItemProps): ReactElement {
  const { memos } = useDeskStores();
  const search = useSearchStore();
  const openInDesk = useOpenInDesk();
  const [editing, setEditing] = useState(false);
  // 고치는 동안 쥐고 있는 메모를 놓는 함수.
  const releaseRef = useRef<(() => void) | null>(null);
  const talk = talkSeconds(call);
  const region = [call.regionName, call.district].filter(Boolean).join(' ');
  const where = [call.brandName, region, call.inflowSourceName].filter(Boolean).join(' · ');

  // 고치는 중에 칸이 닫혀도 메모를 놓는다. 쓰던 글은 저장소가 저장할 때까지 쥔다.
  useEffect(
    () => () => {
      releaseRef.current?.();
    },
    [],
  );

  return (
    <article className="thread__item">
      <div className="thread__top">
        <span className="thread__when">{formatWhen(call.startedAt, now)}</span>
        <StatusBadge status={call.status} />
        {call.answeredByName !== null && (
          <span className="t-3">
            {call.answeredByName}
            {call.pickedUp && t(' · 당겨받음')}
          </span>
        )}
        {talk > 0 && <span className="t-3 num">{formatDuration(talk)}</span>}
        <span className="thread__end">
          <IconButton
            size="s"
            icon="arrow-up-right"
            label={t('상담 화면에서 열기')}
            onClick={() => {
              openInDesk(call.callId, call);
            }}
          />
        </span>
      </div>
      {where !== '' && <div className="thread__where">{where}</div>}
      <div className="thread__memo">
        {editing ? (
          <MemoEditor
            callId={call.callId}
            onDone={(text) => {
              releaseRef.current?.();
              releaseRef.current = null;
              // 저장은 조금 뒤에 끝난다. 그 사이 옛 글이 다시 보이지 않게 먼저 바꿔 적는다.
              search.patchMemo(call.callId, text === '' ? null : text);
              setEditing(false);
            }}
          />
        ) : (
          <MemoText
            memo={call.memo ?? ''}
            query={query}
            onEdit={() => {
              // 목록의 줄에는 메모의 글만 있다. 그 글로 쥐고 고치기 시작한다.
              releaseRef.current = memos.keep(call.callId, call.memo ?? '');
              setEditing(true);
            }}
          />
        )}
      </div>
    </article>
  );
}

// 오른쪽 칸: 한 번호의 통화들. 메모와 함께 최근 것부터 이어서 보인다.
export function CallerThread({ group }: { readonly group: CallerGroup }): ReactElement {
  const store = useSearchStore();
  const { q } = useSearchState();
  const copy = useCopy();
  const now = useSyncedNow();
  const number = group.callerNumber;

  return (
    <>
      <div className="pane-head">
        <h2 className="pane-head__title num">
          {number === null ? t('발신번호 표시 제한') : formatPhone(number)}
        </h2>
        <span className="pane-head__meta">{t('{0}건', group.totalCallCount)}</span>
        <div className="pane-head__end">
          {number !== null && (
            <IconButton
              icon="copy"
              label={t('번호 복사')}
              onClick={() => {
                copy(number, t('번호를 복사했어요'));
              }}
            />
          )}
          <IconButton
            icon="x"
            label={t('닫기')}
            shortcut="Esc"
            onClick={() => {
              store.select(null);
            }}
          />
        </div>
      </div>
      <div className="detail__scroll">
        <div className="thread">
          {group.calls.map((call) => (
            <ThreadItem key={call.callId} call={call} query={q} now={now} />
          ))}
        </div>
        {/* 서버는 한 번호의 통화를 다 주지 않을 수 있다. 잘렸으면 그렇다고 적는다. */}
        {group.matchedCount > group.calls.length && (
          <p className="thread__more">{t('최근 {0}건까지 보임', group.calls.length)}</p>
        )}
      </div>
    </>
  );
}
