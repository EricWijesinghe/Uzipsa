import { Popover } from '@base-ui/react/popover';
import { useRef, useState } from 'react';

import { IconButton } from '../components/IconButton';
import { buttonClassName } from '../components/button-class';
import { t } from '../i18n/i18n';
import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import { Calendar } from './Calendar';
import { describeRange, rangeLength, shiftRange, widestLabel } from './dates';

import type { DateLimits, DateRange } from './dates';
import type { ReactElement } from 'react';

export interface DateSelectorProps {
  readonly value: DateRange;
  readonly onChange: (range: DateRange) => void;
  // 오늘. 이 뒤 날짜는 고를 수 없다.
  readonly today: Date;
  // 이 날 앞은 고를 수 없다.
  readonly min?: Date;
  // 날짜마다의 건수. 0 보다 크면 달력의 그 날짜 아래에 점이 찍힌다.
  readonly countFor?: (day: Date) => number;
  // 건수를 말로 적는 법(예: 통화 12건). 달력에서 그 날짜의 말풍선과 화면 낭독기 이름에 쓴다.
  readonly countLabel?: (count: number) => string;
  // 달 단위의 긴 기간(최근 3 · 6 · 12개월)도 빠른 선택에 낸다. 긴 기간을 보는 화면(통계)만 켠다.
  readonly longPresets?: boolean;
  readonly className?: string;
}

// 하루나 기간을 고른다. 양옆 화살표는 하루(기간이면 그 길이)씩 옮기고, 가운데를 누르면 달력이 펼쳐진다.
export function DateSelector({
  value,
  onChange,
  today,
  min,
  countFor,
  countLabel,
  longPresets = false,
  className,
}: DateSelectorProps): ReactElement {
  const [open, setOpen] = useState(false);
  const popupRef = useRef<HTMLDivElement>(null);

  const limits: DateLimits = { today, min };
  const label = describeRange(value, today);
  const widest = widestLabel(value);
  const length = rangeLength(value);
  const previous = shiftRange(value, -1, limits);
  const next = shiftRange(value, 1, limits);

  const step = (target: DateRange | null): void => {
    if (target !== null) {
      onChange(target);
    }
  };

  return (
    <div className={cx('datesel', className)} role="group" aria-label={t('날짜')}>
      <IconButton
        className="datesel__step"
        icon="chevron-left"
        label={length > 1 ? t('이전 {0}일', length) : t('전날')}
        disabled={previous === null}
        onClick={() => {
          step(previous);
        }}
      />
      <Popover.Root open={open} onOpenChange={setOpen}>
        <Popover.Trigger className={buttonClassName({ size: 's' }, 'datesel__btn')}>
          <Icon name="calendar" size={14} />
          {/* 견본(data-wide)은 꾸밈 요소로 그려 자리만 잡는다. 칸의 폭은 보이는 글자와 견본 가운데 긴 쪽이다. */}
          <span className="datesel__main num" data-wide={widest.main}>
            {label.main}
          </span>
          <span className="datesel__note" data-wide={widest.note}>
            {label.note !== null && <span className="datesel__rel">{label.note}</span>}
          </span>
          <Icon name="chevron-down" size={14} />
        </Popover.Trigger>
        <Popover.Portal>
          <Popover.Positioner className="menu-positioner" align="start" sideOffset={4}>
            <Popover.Popup
              ref={popupRef}
              className="calpop"
              aria-label={t('날짜 고르기')}
              // 달력이 열리면 고른 날짜에서 화살표 키를 바로 쓸 수 있게 거기에 초점을 둔다.
              initialFocus={() => popupRef.current?.querySelector<HTMLElement>('[tabindex="0"]')}
            >
              <Calendar
                value={value}
                limits={limits}
                countFor={countFor}
                countLabel={countLabel}
                longPresets={longPresets}
                onCommit={(range) => {
                  onChange(range);
                  setOpen(false);
                }}
              />
            </Popover.Popup>
          </Popover.Positioner>
        </Popover.Portal>
      </Popover.Root>
      <IconButton
        className="datesel__step"
        icon="chevron-right"
        label={length > 1 ? t('다음 {0}일', length) : t('다음 날')}
        disabled={next === null}
        onClick={() => {
          step(next);
        }}
      />
    </div>
  );
}
