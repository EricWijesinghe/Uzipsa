import { fireEvent, render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';

import { Splitter } from './Splitter';
import { useStoredWidth } from './use-stored-width';

import type { WidthRange } from './use-stored-width';
import type { ReactElement } from 'react';

const RANGE: WidthRange = { min: 240, max: 420, initial: 296 };
const KEY = 'test.width';

function Harness({ direction }: { readonly direction: 1 | -1 }): ReactElement {
  const stored = useStoredWidth(KEY, RANGE);
  return (
    <Splitter name="today" label="목록 너비" stored={stored} range={RANGE} direction={direction} />
  );
}

function splitter(): HTMLElement {
  return screen.getByRole('separator', { name: '목록 너비' });
}

describe('칸 사이의 선', () => {
  it('처음에는 정해 둔 너비이고, 저장해 둔 너비가 있으면 그 너비로 뜬다', () => {
    const first = render(<Harness direction={1} />);
    expect(splitter()).toHaveAttribute('aria-valuenow', '296');
    first.unmount();

    window.localStorage.setItem(KEY, '360');
    render(<Harness direction={1} />);
    expect(splitter()).toHaveAttribute('aria-valuenow', '360');
  });

  it('저장된 값이 깨져 있거나 범위를 벗어나 있으면 처음 너비나 범위 안으로 맞춘다', () => {
    window.localStorage.setItem(KEY, 'wide');
    const broken = render(<Harness direction={1} />);
    expect(splitter()).toHaveAttribute('aria-valuenow', '296');
    broken.unmount();

    window.localStorage.setItem(KEY, '9999');
    render(<Harness direction={1} />);
    expect(splitter()).toHaveAttribute('aria-valuenow', '420');
  });

  it('끄는 동안 너비가 따라오고, 놓으면 저장한다', () => {
    render(<Harness direction={1} />);

    fireEvent.pointerDown(splitter(), { button: 0, pointerId: 1, clientX: 300 });
    expect(splitter()).toHaveAttribute('data-active', 'true');

    fireEvent.pointerMove(splitter(), { pointerId: 1, clientX: 340 });
    expect(splitter()).toHaveAttribute('aria-valuenow', '336');
    expect(window.localStorage.getItem(KEY)).toBeNull();

    fireEvent.pointerUp(splitter(), { pointerId: 1, clientX: 350 });
    expect(splitter()).toHaveAttribute('aria-valuenow', '346');
    expect(splitter()).not.toHaveAttribute('data-active');
    expect(window.localStorage.getItem(KEY)).toBe('346');
  });

  it('오른쪽 칸의 선은 오른쪽으로 끌수록 좁아진다', () => {
    render(<Harness direction={-1} />);

    fireEvent.pointerDown(splitter(), { button: 0, pointerId: 1, clientX: 300 });
    fireEvent.pointerUp(splitter(), { pointerId: 1, clientX: 320 });

    expect(splitter()).toHaveAttribute('aria-valuenow', '276');
  });

  it('가장 좁게 · 가장 넓게에서 멈춘다', () => {
    render(<Harness direction={1} />);

    fireEvent.pointerDown(splitter(), { button: 0, pointerId: 1, clientX: 300 });
    fireEvent.pointerMove(splitter(), { pointerId: 1, clientX: 900 });
    expect(splitter()).toHaveAttribute('aria-valuenow', '420');

    fireEvent.pointerUp(splitter(), { pointerId: 1, clientX: 0 });
    expect(splitter()).toHaveAttribute('aria-valuenow', '240');
  });

  it('왼쪽 단추가 아니면 끌리지 않고, 끌지 않을 때의 움직임은 무시한다', () => {
    render(<Harness direction={1} />);

    fireEvent.pointerDown(splitter(), { button: 2, pointerId: 1, clientX: 300 });
    fireEvent.pointerMove(splitter(), { pointerId: 1, clientX: 400 });
    fireEvent.pointerUp(splitter(), { pointerId: 1, clientX: 400 });

    expect(splitter()).toHaveAttribute('aria-valuenow', '296');
    expect(window.localStorage.getItem(KEY)).toBeNull();
  });

  it('두 번 누르면 처음 너비로 돌아가고 저장한 것을 지운다', async () => {
    const user = userEvent.setup();
    window.localStorage.setItem(KEY, '400');
    render(<Harness direction={1} />);

    await user.dblClick(splitter());

    expect(splitter()).toHaveAttribute('aria-valuenow', '296');
    expect(window.localStorage.getItem(KEY)).toBeNull();
  });

  it('초점을 두고 화살표 키로 16px 씩 바꾼다', async () => {
    const user = userEvent.setup();
    render(<Harness direction={1} />);

    splitter().focus();
    await user.keyboard('{ArrowRight}{ArrowRight}{ArrowLeft}');

    expect(splitter()).toHaveAttribute('aria-valuenow', '312');
    expect(window.localStorage.getItem(KEY)).toBe('312');
  });
});
