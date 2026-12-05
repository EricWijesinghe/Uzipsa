import { Tooltip } from '../components/Tooltip';
import { formatMonthDay } from '../format/time';
import { t } from '../i18n/i18n';
import { cx } from '../internal/cx';

import { toYmd, weekdayName } from './dates';

import type { ReactElement } from 'react';

export interface DayFlags {
  // 보고 있는 달의 날짜인지(앞뒤 달로 채운 칸은 흐리다).
  readonly inMonth: boolean;
  readonly today: boolean;
  readonly inRange: boolean;
  readonly rangeStart: boolean;
  readonly rangeEnd: boolean;
  readonly selectable: boolean;
  // 화살표 키가 지금 가리키는 날. Tab 으로 달력에 들어오면 여기로 온다.
  readonly cursor: boolean;
}

export interface CalendarDayProps {
  readonly date: Date;
  readonly flags: DayFlags;
  // 0 보다 크면 날짜 아래에 점을 찍는다.
  readonly count: number;
  readonly countLabel: ((count: number) => string) | undefined;
  readonly onPick: (date: Date, extend: boolean) => void;
  readonly onDragStart: (date: Date) => void;
  readonly onDragOver: (date: Date) => void;
}

function dayClassName(date: Date, flags: DayFlags): string {
  return cx(
    'cal__day',
    !flags.inMonth && 'cal__day--out',
    flags.today && 'cal__day--today',
    flags.inRange && 'cal__day--in',
    (flags.rangeStart || flags.rangeEnd) && 'cal__day--edge',
    flags.rangeStart && 'cal__day--from',
    flags.rangeEnd && 'cal__day--to',
    date.getDay() === 0 && 'cal__day--sun',
  );
}

export function CalendarDay({
  date,
  flags,
  count,
  countLabel,
  onPick,
  onDragStart,
  onDragOver,
}: CalendarDayProps): ReactElement {
  const note = count > 0 && countLabel !== undefined ? countLabel(count) : null;
  const name = t('{0} {1}요일', formatMonthDay(date), weekdayName(date));

  const button = (
    <button
      type="button"
      className={dayClassName(date, flags)}
      data-day={toYmd(date)}
      tabIndex={flags.cursor ? 0 : -1}
      disabled={!flags.selectable}
      aria-pressed={flags.inRange}
      aria-label={note === null ? name : `${name}, ${note}`}
      onClick={(event) => {
        onPick(date, event.shiftKey);
      }}
      onPointerDown={(event) => {
        // 왼쪽 버튼으로 끌 때만 기간을 고른다.
        if (event.button === 0 && !event.shiftKey) {
          onDragStart(date);
        }
      }}
      onPointerEnter={() => {
        onDragOver(date);
      }}
    >
      <span>{date.getDate()}</span>
      {count > 0 && <i className="cal__dot" aria-hidden="true" />}
    </button>
  );

  return note === null ? (
    button
  ) : (
    <Tooltip label={note} hoverOnly>
      {button}
    </Tooltip>
  );
}
