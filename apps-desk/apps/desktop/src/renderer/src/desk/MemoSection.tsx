import { Button, formatWhen, Icon, t, Textarea, Tooltip } from '@desk/ui';
import { useCallback, useEffect, useId, useLayoutEffect, useRef } from 'react';

import { useProfile } from '../app/auth-context';
import { useLiveStore } from '../live/live-context';

import { useDeskStores, useLookupState, useMemoState } from './desk-context';
import { MEMO_MAX_LENGTH } from './memo-store';

import type { MemoState } from './memo-store';
import type { ReactElement, ReactNode, RefObject } from 'react';

// 저장 상태. 저장 단추가 없으므로 저장됐는지는 여기서만 알 수 있다.
export function MemoMeta({ memo }: { readonly memo: MemoState }): ReactElement {
  const myId = useProfile()?.id ?? null;
  const now = useLiveStore().now();

  if (memo.status === 'failed') {
    return (
      <span className="section__meta" data-state="failed" role="alert">
        <Icon name="alert" size={12} />
        {t('저장하지 못했어요')}
      </span>
    );
  }
  if (memo.status === 'saving') {
    return <span className="section__meta">{t('저장 중')}</span>;
  }
  if (memo.status === 'saved' && memo.savedAt !== null) {
    const other = memo.savedBy !== null && memo.savedBy.userId !== myId ? memo.savedBy.name : null;
    return (
      <span className="section__meta" data-state="saved">
        <Icon name="check" size={12} />
        {t('저장됨 {0}', formatWhen(memo.savedAt, now))}
        {other !== null && ` · ${other}`}
      </span>
    );
  }
  return <span className="section__meta" />;
}

// Alt+1 ~ Alt+6 이 앞에서부터 차례로 붙는다.
const SHORTCUT_COUNT = 6;

function tagIndexOf(event: KeyboardEvent): number | null {
  // Alt 와 함께 누른 숫자는 운영체제에 따라 다른 글자가 되므로 글자가 아니라 자판의 자리로 본다.
  const digit = /^Digit([1-6])$/.exec(event.code)?.[1];
  if (digit === undefined || !event.altKey || event.ctrlKey || event.metaKey) {
    return null;
  }
  return Number(digit) - 1;
}

export interface MemoFieldProps {
  readonly callId: number;
  readonly fieldRef?: RefObject<HTMLTextAreaElement | null> | undefined;
  readonly className?: string | undefined;
  // 글 칸 아래에 붙이는 것(빠른 태그).
  readonly children?: ReactNode;
}

// 메모의 제목 줄(저장 상태)과 글 칸. 입력하는 대로 저장된다.
export function MemoField({ callId, fieldRef, className, children }: MemoFieldProps): ReactElement {
  const { memos } = useDeskStores();
  const memo = useMemoState(callId);
  const titleId = useId();

  return (
    <div className={className === undefined ? 'section' : `section ${className}`}>
      <div className="section__head">
        <h3 className="section__title" id={titleId}>
          {t('메모')}
        </h3>
        <MemoMeta memo={memo} />
      </div>
      <Textarea
        ref={fieldRef}
        className="memo"
        aria-labelledby={titleId}
        maxLength={MEMO_MAX_LENGTH}
        spellCheck={false}
        value={memo.text}
        onChange={(event) => {
          memos.edit(callId, event.target.value);
        }}
        onBlur={() => {
          memos.flush(callId);
        }}
      />
      {children}
    </div>
  );
}

// 통화의 메모와 빠른 태그.
export function MemoSection({ callId }: { readonly callId: number }): ReactElement {
  const { memos } = useDeskStores();
  const memo = useMemoState(callId);
  const { quickTags } = useLookupState();
  const fieldRef = useRef<HTMLTextAreaElement>(null);
  // 태그를 넣은 뒤 커서를 둘 자리. 글이 다시 그려진 다음에 옮긴다.
  const caretRef = useRef<number | null>(null);

  const insertTag = useCallback(
    (tag: string) => {
      const area = fieldRef.current;
      if (area === null) {
        return;
      }
      const before = area.value.slice(0, area.selectionStart);
      const after = area.value.slice(area.selectionEnd);
      const inserted = `${before !== '' && !/\s$/.test(before) ? ' ' : ''}[${tag}] `;
      const next = `${before}${inserted}${after}`;
      if (next.length > MEMO_MAX_LENGTH) {
        return;
      }
      caretRef.current = before.length + inserted.length;
      memos.edit(callId, next);
    },
    [memos, callId],
  );

  useLayoutEffect(() => {
    if (caretRef.current !== null && fieldRef.current !== null) {
      fieldRef.current.focus();
      fieldRef.current.setSelectionRange(caretRef.current, caretRef.current);
      caretRef.current = null;
    }
  }, [memo.text]);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent): void => {
      const tag = quickTags[tagIndexOf(event) ?? -1];
      if (tag !== undefined) {
        event.preventDefault();
        insertTag(tag.name);
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [insertTag, quickTags]);

  return (
    <MemoField callId={callId} fieldRef={fieldRef}>
      {/* 관리자가 태그를 다 지웠거나 아직 못 받았으면 줄 자체가 없다. */}
      {quickTags.length > 0 && (
        <div className="quicktags" role="group" aria-label={t('빠른 태그')}>
          {quickTags.map((tag, index) => (
            // 단축키는 앞의 여섯 개에만 붙는다.
            <Tooltip
              key={tag.id}
              label={t('태그 넣기')}
              shortcut={index < SHORTCUT_COUNT ? `Alt+${index + 1}` : undefined}
            >
              <Button
                size="s"
                onClick={() => {
                  insertTag(tag.name);
                }}
              >
                {tag.name}
              </Button>
            </Tooltip>
          ))}
        </div>
      )}
    </MemoField>
  );
}
