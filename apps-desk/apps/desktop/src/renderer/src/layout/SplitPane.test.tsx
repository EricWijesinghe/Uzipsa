import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { createPortal } from 'react-dom';
import { describe, expect, it, vi } from 'vitest';

import { BreakpointContext } from '../shell/breakpoint';

import { KEEP_DETAIL_ATTRIBUTE, SplitPane } from './SplitPane';

import type { Breakpoint } from '../shell/breakpoint';
import type { ReactElement } from 'react';

interface HarnessProps {
  readonly breakpoint: Breakpoint;
  readonly open: boolean;
  readonly onCloseDetail: () => void;
}

function Harness({ breakpoint, open, onCloseDetail }: HarnessProps): ReactElement {
  const keep = { [KEEP_DETAIL_ATTRIBUTE]: '' };
  return (
    <BreakpointContext value={breakpoint}>
      <SplitPane
        storageKey="test"
        listLabel="통화 목록"
        list={
          <>
            <button type="button" {...keep}>
              다른 줄
            </button>
            <p>목록의 빈 자리</p>
          </>
        }
        detail={
          open ? (
            <>
              <p>상세 내용</p>
              {createPortal(<button type="button">메뉴의 항목</button>, document.body)}
            </>
          ) : null
        }
        onCloseDetail={onCloseDetail}
      />
    </BreakpointContext>
  );
}

function split(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.split');
  if (element === null) {
    throw new Error('두 칸이 그려지지 않았다');
  }
  return element;
}

describe('목록 | 상세 두 칸', () => {
  it('상세가 없으면 닫혀 있고, 있으면 열린다', () => {
    const view = render(<Harness breakpoint="wide" open={false} onCloseDetail={vi.fn()} />);
    expect(split()).not.toHaveAttribute('data-detail');

    view.rerender(<Harness breakpoint="wide" open onCloseDetail={vi.fn()} />);
    expect(split()).toHaveAttribute('data-detail', 'open');
    expect(screen.getByRole('region', { name: '상세' })).toHaveTextContent('상세 내용');
  });

  it('상세 칸 너비는 저장해 둔 값으로 뜬다', () => {
    window.localStorage.setItem('counselor.split.test', '500');
    render(<Harness breakpoint="wide" open onCloseDetail={vi.fn()} />);

    expect(split().style.getPropertyValue('--detail-w')).toBe('500px');
  });

  it('Esc 로 상세 칸을 닫는다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="wide" open onCloseDetail={onCloseDetail} />);

    await user.keyboard('{Escape}');

    expect(onCloseDetail).toHaveBeenCalledTimes(1);
  });

  it('닫혀 있을 때의 Esc 는 아무 일도 하지 않는다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="wide" open={false} onCloseDetail={onCloseDetail} />);

    await user.keyboard('{Escape}');

    expect(onCloseDetail).not.toHaveBeenCalled();
  });

  it('넓은 창에서는 목록을 눌러도 상세 칸이 닫히지 않는다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="mid" open onCloseDetail={onCloseDetail} />);

    await user.click(screen.getByText('목록의 빈 자리'));

    expect(onCloseDetail).not.toHaveBeenCalled();
  });

  it('좁은 창에서는 상세 칸이 떠 있어서, 바깥을 누르면 닫힌다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="narrow" open onCloseDetail={onCloseDetail} />);

    await user.click(screen.getByText('상세 내용'));
    expect(onCloseDetail).not.toHaveBeenCalled();

    await user.click(screen.getByText('목록의 빈 자리'));
    expect(onCloseDetail).toHaveBeenCalledTimes(1);
  });

  // 메뉴는 화면 맨 바깥에 그려진다. 바깥을 누른 것으로 치면 항목이 눌리기 전에 상세 칸과 메뉴가 같이 사라진다.
  it('좁은 창에서 상세 칸이 띄운 메뉴를 눌러도 상세 칸이 닫히지 않는다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="narrow" open onCloseDetail={onCloseDetail} />);

    await user.click(screen.getByRole('button', { name: '메뉴의 항목' }));

    expect(onCloseDetail).not.toHaveBeenCalled();
  });

  it('닫지 않을 자리로 표시한 곳(다른 줄 고르기)을 누르면 떠 있는 상세 칸이 닫히지 않는다', async () => {
    const user = userEvent.setup();
    const onCloseDetail = vi.fn<() => void>();
    render(<Harness breakpoint="compact" open onCloseDetail={onCloseDetail} />);

    await user.click(screen.getByRole('button', { name: '다른 줄' }));

    expect(onCloseDetail).not.toHaveBeenCalled();
  });
});
