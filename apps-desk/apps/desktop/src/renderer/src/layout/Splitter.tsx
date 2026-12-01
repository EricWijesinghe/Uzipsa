import { useRef, useState } from 'react';

import type { StoredWidth, WidthRange } from './use-stored-width';
import type { KeyboardEvent, PointerEvent, ReactElement } from 'react';

export interface SplitterProps {
  // 어느 칸의 너비를 바꾸는 선인지. 스타일이 이 이름으로 선의 자리를 잡는다.
  readonly name: string;
  readonly label: string;
  readonly stored: StoredWidth;
  readonly range: WidthRange;
  // 선의 왼쪽 칸을 바꾸면 1, 오른쪽 칸을 바꾸면 -1(오른쪽으로 끌수록 좁아진다).
  readonly direction: 1 | -1;
}

const KEY_STEP = 16;

// 칸 사이의 선. 끌어서 너비를 바꾸고, 두 번 누르면 처음 너비로 돌아간다. 초점을 두고 화살표 키로도 바꾼다.
export function Splitter({ name, label, stored, range, direction }: SplitterProps): ReactElement {
  const dragRef = useRef<{ readonly startX: number; readonly startWidth: number } | null>(null);
  const [active, setActive] = useState(false);

  const widthAt = (clientX: number): number | null => {
    const drag = dragRef.current;
    return drag === null ? null : drag.startWidth + (clientX - drag.startX) * direction;
  };

  const onPointerDown = (event: PointerEvent<HTMLDivElement>): void => {
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    // 포인터를 붙잡아 두면 선 밖으로 벗어나도 계속 끌리고 커서 모양도 유지된다.
    event.currentTarget.setPointerCapture(event.pointerId);
    dragRef.current = { startX: event.clientX, startWidth: stored.width };
    setActive(true);
  };
  const onPointerMove = (event: PointerEvent<HTMLDivElement>): void => {
    const width = widthAt(event.clientX);
    if (width !== null) {
      stored.preview(width);
    }
  };
  const onPointerUp = (event: PointerEvent<HTMLDivElement>): void => {
    const width = widthAt(event.clientX);
    dragRef.current = null;
    setActive(false);
    if (width !== null) {
      stored.commit(width);
    }
  };
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') {
      return;
    }
    event.preventDefault();
    const step = event.key === 'ArrowRight' ? KEY_STEP : -KEY_STEP;
    stored.commit(stored.width + step * direction);
  };

  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- 초점을 받고 값(너비)을 가진 separator 는 조작하는 요소다(창 나눔 선). 규칙은 separator 를 늘 꾸밈 선으로만 본다.
    <div
      className="splitter"
      data-split={name}
      data-active={active ? 'true' : undefined}
      role="separator"
      aria-orientation="vertical"
      aria-label={label}
      aria-valuenow={stored.width}
      aria-valuemin={range.min}
      aria-valuemax={range.max}
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- 위와 같은 이유. 화살표 키로 너비를 바꾸려면 초점을 받아야 한다.
      tabIndex={0}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={onPointerUp}
      onPointerCancel={onPointerUp}
      onDoubleClick={stored.reset}
      onKeyDown={onKeyDown}
    />
  );
}
