import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { Button } from './Button';
import { ContextMenu, Menu } from './Menu';

import type { MenuRootSections } from './menu-entries';

function setup(sections: MenuRootSections): ReturnType<typeof userEvent.setup> {
  render(<Menu trigger={<Button>열기</Button>} sections={sections} />);
  return userEvent.setup();
}

describe('Menu', () => {
  it('버튼을 누르면 펼쳐지고 항목을 누르면 그 일을 하고 닫힌다', async () => {
    const onSelect = vi.fn();
    const user = setup([[{ kind: 'item', label: '번호 복사', onSelect }]]);

    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '열기' }));
    await user.click(await screen.findByRole('menuitem', { name: '번호 복사' }));

    expect(onSelect).toHaveBeenCalledOnce();
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('화살표 키로 옮기고 Enter 로 고른다', async () => {
    const first = vi.fn();
    const second = vi.fn();
    const user = setup([
      [
        { kind: 'item', label: '탭으로 열기', onSelect: first },
        { kind: 'item', label: '번호 복사', onSelect: second },
      ],
    ]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    await screen.findByRole('menu');
    await user.keyboard('{ArrowDown}{ArrowDown}{Enter}');

    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledOnce();
  });

  it('꺼진 항목은 눌러도 아무 일도 하지 않는다', async () => {
    const onSelect = vi.fn();
    const user = setup([[{ kind: 'item', label: '다른 탭 닫기', disabled: true, onSelect }]]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    const item = await screen.findByRole('menuitem', { name: '다른 탭 닫기' });
    await user.click(item);

    expect(item).toHaveAttribute('aria-disabled', 'true');
    expect(onSelect).not.toHaveBeenCalled();
  });

  it('고르는 묶음은 지금 값에 표시가 붙고, 다른 것을 누르면 그 값을 알린다', async () => {
    const onChange = vi.fn();
    const user = setup([
      [
        {
          kind: 'choice',
          label: '상태',
          value: 'all',
          onChange,
          options: [
            { value: 'all', label: '전체' },
            { value: 'missed', label: '부재중' },
          ],
        },
      ],
    ]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    expect(await screen.findByRole('menuitemradio', { name: '전체' })).toBeChecked();
    await user.click(screen.getByRole('menuitemradio', { name: '부재중' }));

    expect(onChange).toHaveBeenCalledExactlyOnceWith('missed');
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('곁글이 그 줄의 설명이면 이름 옆에 붙여 적도록 표시해 둔다', async () => {
    const user = setup([
      [
        {
          kind: 'choice',
          label: '050 번호',
          value: 'all',
          about: true,
          onChange: vi.fn(),
          options: [
            { value: 'all', label: '전체' },
            { value: '050712340001', label: '0507-1234-0001', hint: '맑은집 · 목포시 · 네이버' },
          ],
        },
      ],
    ]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    const option = await screen.findByRole('menuitemradio', { name: /0507-1234-0001/ });

    expect(option).toHaveClass('menu__item--about');
    expect(option).toHaveTextContent('맑은집 · 목포시 · 네이버');
  });

  it('구획 사이에만 구분선을 넣고, 빈 구획은 건너뛴다', async () => {
    const noop = (): void => undefined;
    const user = setup([
      [{ kind: 'item', label: '설정', onSelect: noop }],
      [],
      [{ kind: 'item', label: '로그아웃', onSelect: noop }],
    ]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    const menu = await screen.findByRole('menu');

    expect(within(menu).getAllByRole('separator')).toHaveLength(1);
  });

  it('펼칠 때마다 알린다', async () => {
    const onOpen = vi.fn();
    const noop = (): void => undefined;
    render(
      <Menu
        trigger={<Button>열기</Button>}
        sections={[[{ kind: 'item', label: '설정', onSelect: noop }]]}
        onOpen={onOpen}
      />,
    );
    const user = userEvent.setup();

    await user.click(screen.getByRole('button', { name: '열기' }));
    await user.click(await screen.findByRole('menuitem', { name: '설정' }));
    await user.click(screen.getByRole('button', { name: '열기' }));
    await screen.findByRole('menu');

    expect(onOpen).toHaveBeenCalledTimes(2);
  });
});

describe('Menu 의 목록으로 바뀌는 항목', () => {
  function stepSections(onPick: (name: string) => void, onClose: () => void): MenuRootSections {
    return [
      [
        {
          kind: 'step',
          label: '브랜드 정하기',
          icon: 'tag',
          sections: [
            [
              {
                kind: 'item',
                label: '가브랜드',
                onSelect: () => {
                  onPick('가브랜드');
                },
              },
              {
                kind: 'item',
                label: '나브랜드',
                onSelect: () => {
                  onPick('나브랜드');
                },
              },
            ],
          ],
        },
      ],
      [{ kind: 'item', label: '탭 닫기', onSelect: onClose }],
    ];
  }

  it('누르면 메뉴가 그 목록으로 바뀌고, 고르면 닫힌다', async () => {
    const onPick = vi.fn();
    const onClose = vi.fn();
    const user = setup(stepSections(onPick, onClose));

    await user.click(screen.getByRole('button', { name: '열기' }));
    await user.click(await screen.findByRole('menuitem', { name: '브랜드 정하기' }));

    expect(await screen.findByRole('menuitem', { name: '가브랜드' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: '탭 닫기' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('menu')).toHaveLength(1);

    await user.click(screen.getByRole('menuitem', { name: '나브랜드' }));

    expect(onPick).toHaveBeenCalledExactlyOnceWith('나브랜드');
    expect(onClose).not.toHaveBeenCalled();
    await waitFor(() => {
      expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    });
  });

  it('목록에서 화살표 키로 옮기고 Enter 로 고른다', async () => {
    const onPick = vi.fn();
    const user = setup(stepSections(onPick, vi.fn()));

    await user.click(screen.getByRole('button', { name: '열기' }));
    await screen.findByRole('menu');
    await user.keyboard('{ArrowDown}{Enter}');
    await screen.findByRole('menuitem', { name: '가브랜드' });
    // 새로 뜬 목록이 초점을 받은 뒤에 누른다.
    await waitFor(() => {
      expect(screen.getByRole('menu').contains(document.activeElement)).toBe(true);
    });
    await user.keyboard('{ArrowDown}{ArrowDown}{Enter}');

    expect(onPick).toHaveBeenCalledExactlyOnceWith('나브랜드');
  });

  it('고르지 않고 닫았다가 다시 펼치면 처음 메뉴다', async () => {
    const user = setup(stepSections(vi.fn(), vi.fn()));

    await user.click(screen.getByRole('button', { name: '열기' }));
    await user.click(await screen.findByRole('menuitem', { name: '브랜드 정하기' }));
    await screen.findByRole('menuitem', { name: '가브랜드' });
    await user.keyboard('{Escape}');
    await waitFor(() => {
      expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    });
    await user.click(screen.getByRole('button', { name: '열기' }));

    expect(await screen.findByRole('menuitem', { name: '브랜드 정하기' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: '가브랜드' })).not.toBeInTheDocument();
  });

  it('꺼진 항목은 눌러도 바뀌지 않는다', async () => {
    const user = setup([
      [
        {
          kind: 'step',
          label: '받은 사람 고치기',
          disabled: true,
          sections: [[{ kind: 'item', label: '김상담', onSelect: vi.fn() }]],
        },
      ],
    ]);

    await user.click(screen.getByRole('button', { name: '열기' }));
    await user.click(await screen.findByRole('menuitem', { name: '받은 사람 고치기' }));

    expect(screen.queryByRole('menuitem', { name: '김상담' })).not.toBeInTheDocument();
  });
});

describe('ContextMenu', () => {
  it('오른쪽 클릭한 곳에 메뉴를 펼친다', async () => {
    const onSelect = vi.fn();
    render(
      <ContextMenu sections={[[{ kind: 'item', label: '번호 복사', onSelect }]]}>
        <div>통화 줄</div>
      </ContextMenu>,
    );
    const user = userEvent.setup();

    fireEvent.contextMenu(screen.getByText('통화 줄'));
    await user.click(await screen.findByRole('menuitem', { name: '번호 복사' }));

    expect(onSelect).toHaveBeenCalledOnce();
  });

  it('넣을 항목이 없으면 메뉴를 붙이지 않는다', () => {
    render(
      <ContextMenu sections={[[]]}>
        <div>통화 줄</div>
      </ContextMenu>,
    );

    fireEvent.contextMenu(screen.getByText('통화 줄'));

    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });
});
