import { useEffect, useEffectEvent, useRef, useState } from 'react';

import { Button } from '../components/Button';
import { IconButton } from '../components/IconButton';
import { formatMonthDay } from '../format/time';
import { t } from '../i18n/i18n';

import { CalendarDay } from './CalendarDay';
import { dateForKey } from './calendar-keys';
import {
  addMonths,
  isInRange,
  isSameDay,
  isSameMonth,
  isSameRange,
  isSelectable,
  monthWeeks,
  normalizeRange,
  rangeLength,
  rangePresets,
  startOfDay,
  toYmd,
  weekdayNames,
} from './dates';

import type { DateLimits, DateRange } from './dates';
import type { KeyboardEvent, ReactElement } from 'react';

export interface CalendarProps {
  readonly value: DateRange;
  readonly limits: DateLimits;
  readonly countFor: ((day: Date) => number) | undefined;
  readonly countLabel: ((count: number) => string) | undefined;
  readonly longPresets: boolean;
  readonly onCommit: (range: DateRange) => void;
}

function firstOfMonth(date: Date): Date {
  return new Date(date.getFullYear(), date.getMonth(), 1);
}

function summary(range: DateRange): string {
  if (isSameDay(range.from, range.to)) {
    return formatMonthDay(range.from);
  }
  return t(
    '{0} ~ {1} · {2}일',
    formatMonthDay(range.from),
    formatMonthDay(range.to),
    rangeLength(range),
  );
}

// 하루를 누르면 그날, 끌거나 Shift 를 누른 채 누르면 기간을 고른다. 고르는 즉시 onCommit 을 부른다.
export function Calendar({
  value,
  limits,
  countFor,
  countLabel,
  longPresets,
  onCommit,
}: CalendarProps): ReactElement {
  const [view, setView] = useState(() => firstOfMonth(value.to));
  const [cursor, setCursor] = useState(value.to);
  // 끄는 동안에만 있는, 아직 확정하지 않은 구간.
  const [draft, setDraft] = useState<DateRange | null>(null);
  const dragRef = useRef<{ anchor: Date; last: Date } | null>(null);
  const gridRef = useRef<HTMLDivElement>(null);
  const focusPendingRef = useRef(false);

  const today = startOfDay(limits.today);
  const shown = draft ?? value;
  const previousMonthOff = !isSelectable(new Date(view.getFullYear(), view.getMonth(), 0), limits);
  const nextMonthOff = !isSelectable(addMonths(view, 1), limits);

  const finishDrag = useEffectEvent(() => {
    const current = dragRef.current;
    dragRef.current = null;
    setDraft(null);
    // 제자리에서 놓은 것은 그냥 누른 것이다 — 버튼의 click 이 처리한다.
    if (current !== null && !isSameDay(current.anchor, current.last)) {
      onCommit(normalizeRange(current.anchor, current.last, limits));
    }
  });

  useEffect(() => {
    const handlePointerUp = (): void => {
      finishDrag();
    };
    // 달력 밖에서 손을 떼도 끌기가 끝나야 한다.
    window.addEventListener('pointerup', handlePointerUp);
    return () => {
      window.removeEventListener('pointerup', handlePointerUp);
    };
  }, []);

  useEffect(() => {
    if (focusPendingRef.current) {
      focusPendingRef.current = false;
      gridRef.current?.querySelector<HTMLElement>(`[data-day="${toYmd(cursor)}"]`)?.focus();
    }
  }, [cursor, view]);

  const handleKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    const target = dateForKey(event.key, cursor);
    if (target === null) {
      return;
    }
    event.preventDefault();
    const next = normalizeRange(target, target, limits).from;
    focusPendingRef.current = true;
    setCursor(next);
    if (!isSameMonth(next, view)) {
      setView(firstOfMonth(next));
    }
  };

  const handlePick = (date: Date, extend: boolean): void => {
    onCommit(normalizeRange(extend ? value.from : date, date, limits));
  };

  const handleDragOver = (date: Date): void => {
    const current = dragRef.current;
    if (current === null || isSameDay(current.last, date)) {
      return;
    }
    dragRef.current = { anchor: current.anchor, last: date };
    setDraft(normalizeRange(current.anchor, date, limits));
  };

  return (
    <>
      <div className="cal__presets">
        {rangePresets(limits, longPresets).map((preset) => (
          <button
            key={preset.label}
            type="button"
            className="cal__preset"
            aria-pressed={isSameRange(preset.range, value)}
            onClick={() => {
              onCommit(preset.range);
            }}
          >
            {preset.label}
          </button>
        ))}
      </div>
      <div className="cal">
        <div className="cal__head">
          <span className="cal__title num" aria-live="polite">
            {t('{0}년 {1}월', view.getFullYear(), view.getMonth() + 1)}
          </span>
          <IconButton
            icon="chevron-up"
            size="s"
            label={t('이전 달')}
            shortcut="PageUp"
            disabled={previousMonthOff}
            onClick={() => {
              setView(addMonths(view, -1));
            }}
          />
          <IconButton
            icon="chevron-down"
            size="s"
            label={t('다음 달')}
            shortcut="PageDown"
            disabled={nextMonthOff}
            onClick={() => {
              setView(addMonths(view, 1));
            }}
          />
        </div>
        <div className="cal__wd" aria-hidden="true">
          {weekdayNames().map((name, weekday) => (
            <span key={name} className={weekday === 0 ? 'cal__day--sun' : undefined}>
              {name}
            </span>
          ))}
        </div>
        {/* 화살표 키로 날짜를 옮긴다. 초점은 늘 날짜 버튼에 있고, 여기서는 올라온 키만 받는다. */}
        {/* eslint-disable-next-line jsx-a11y/no-static-element-interactions -- 키를 받는 것은 안의 날짜 버튼이고, 여기서는 버튼에서 올라온 키를 한 곳에서 처리할 뿐이다. */}
        <div ref={gridRef} className="cal__grid" onKeyDown={handleKeyDown}>
          {monthWeeks(view).map((week) => (
            <div key={toYmd(week[0] ?? view)} className="cal__row">
              {week.map((date) => (
                <CalendarDay
                  key={toYmd(date)}
                  date={date}
                  flags={{
                    inMonth: isSameMonth(date, view),
                    today: isSameDay(date, today),
                    inRange: isInRange(date, shown),
                    rangeStart: isSameDay(date, shown.from),
                    rangeEnd: isSameDay(date, shown.to),
                    selectable: isSelectable(date, limits),
                    cursor: isSameDay(date, cursor),
                  }}
                  count={countFor !== undefined && isSelectable(date, limits) ? countFor(date) : 0}
                  countLabel={countLabel}
                  onPick={handlePick}
                  onDragStart={(start) => {
                    dragRef.current = { anchor: start, last: start };
                  }}
                  onDragOver={handleDragOver}
                />
              ))}
            </div>
          ))}
        </div>
        <div className="cal__foot">
          <Button
            variant="accentText"
            size="s"
            onClick={() => {
              onCommit({ from: today, to: today });
            }}
          >
            {t('오늘')}
          </Button>
          <span className="cal__sel num">{summary(shown)}</span>
        </div>
      </div>
    </>
  );
}
