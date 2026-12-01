import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { Icon } from '../icons/Icon';

import { Avatar, Badge, Count } from './Badge';
import { Empty, InfoBar, Loader } from './Feedback';
import { ListRow, StaticListRow } from './ListRow';
import { TabPanel, Tabs } from './Tabs';

import type { ReactElement } from 'react';

describe('Badge · Count · Avatar', () => {
  it('상태 색을 class 로 붙인다', () => {
    render(<Badge tone="miss">부재중</Badge>);

    expect(screen.getByText('부재중')).toHaveClass('badge', 'badge--miss');
  });

  it('숫자가 무엇을 세는지 이름으로 알린다', () => {
    render(<Count value={2} label="부재중 2통" />);

    expect(screen.getByRole('img', { name: '부재중 2통' })).toHaveTextContent('2');
  });

  it('이름의 첫 글자를 보인다', () => {
    const { container } = render(<Avatar name="김상담" />);

    expect(container).toHaveTextContent('김');
  });
});

describe('Icon', () => {
  it('꾸밈으로만 그린다', () => {
    const { container } = render(<Icon name="check" size={14} />);
    const svg = container.querySelector('svg');

    expect(svg).toHaveAttribute('aria-hidden', 'true');
    expect(svg).toHaveAttribute('width', '14');
    expect(svg?.querySelector('path')).toHaveAttribute('d', 'm5 12.5 4.5 4.5L19 7.5');
  });

  it('선 · 원 · 둥근 사각형을 섞어 그린다', () => {
    const { container } = render(<Icon name="calendar" />);

    expect(container.querySelector('rect')).toHaveAttribute('rx', '3');
    expect(container.querySelectorAll('path')).toHaveLength(2);
    expect(render(<Icon name="search" />).container.querySelector('circle')).toHaveAttribute(
      'r',
      '6.5',
    );
  });
});

describe('ListRow', () => {
  it('누르면 알리고, 고른 줄을 표시한다', async () => {
    const onClick = vi.fn();
    render(
      <ListRow selected title="010-2345-7788" description="목포시 · 맑은집" onClick={onClick} />,
    );
    const row = screen.getByRole('button', { name: /010-2345-7788/ });

    await userEvent.setup().click(row);

    expect(row).toHaveAttribute('aria-current', 'true');
    expect(row).toHaveTextContent('목포시 · 맑은집');
    expect(onClick).toHaveBeenCalledOnce();
  });

  it('보기만 하는 줄은 버튼이 아니다', () => {
    render(<StaticListRow title="010-6161-2020" />);

    expect(screen.queryByRole('button')).not.toBeInTheDocument();
    expect(screen.getByText('010-6161-2020')).toBeInTheDocument();
  });
});

describe('Tabs', () => {
  const tabs = [
    { value: 'memo', label: '메모' },
    { value: 'history', label: '지난 상담' },
  ] as const;

  it('고른 탭의 내용만 보이고, 다른 탭을 누르면 그 값을 알린다', async () => {
    const onChange = vi.fn();
    render(
      <Tabs label="통화 내용" value="memo" tabs={tabs} onChange={onChange}>
        <TabPanel value="memo">메모 내용</TabPanel>
        <TabPanel value="history">지난 상담 내용</TabPanel>
      </Tabs>,
    );

    expect(screen.getByRole('tab', { name: '메모' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText('메모 내용')).toBeInTheDocument();
    expect(screen.queryByText('지난 상담 내용')).not.toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole('tab', { name: '지난 상담' }));

    expect(onChange).toHaveBeenCalledExactlyOnceWith('history');
  });

  it('고른 탭이 탭 줄 밖으로 밀려나 있으면 보이는 데까지만 민다', () => {
    // 탭 줄은 100px 만 보이고, 80px 짜리 탭 둘이 나란하다.
    vi.spyOn(Element.prototype, 'clientWidth', 'get').mockReturnValue(100);
    vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockReturnValue(80);
    vi.spyOn(HTMLElement.prototype, 'offsetLeft', 'get').mockImplementation(function left(
      this: HTMLElement,
    ) {
      return this.textContent === '지난 상담' ? 80 : 0;
    });
    const show = (value: 'memo' | 'history'): ReactElement => (
      <Tabs label="통화 내용" value={value} tabs={tabs} onChange={vi.fn()} />
    );
    const { rerender } = render(show('memo'));
    const list = screen.getByRole('tablist', { name: '통화 내용' });

    expect(list.scrollLeft).toBe(0);

    rerender(show('history'));

    expect(list.scrollLeft).toBe(60);

    rerender(show('memo'));

    expect(list.scrollLeft).toBe(0);
    vi.restoreAllMocks();
  });
});

describe('InfoBar · Empty · Loader', () => {
  it('급한 알림은 바로 읽히게 한다', () => {
    render(
      <InfoBar tone="miss" title="서버 연결 끊김">
        울림이 오지 않아요
      </InfoBar>,
    );

    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김울림이 오지 않아요');
  });

  it('급하지 않은 알림은 조용히 알린다', () => {
    render(<InfoBar title="새 버전이 있어요" />);

    expect(screen.getByRole('status')).toHaveTextContent('새 버전이 있어요');
  });

  it('제목 없이 본문만 주면 한 줄짜리 알림이다: 굵은 제목 없이 본문이 그대로 보인다', () => {
    render(<InfoBar tone="miss">아이디 또는 비밀번호가 맞지 않아요</InfoBar>);

    const bar = screen.getByRole('alert');

    expect(bar).toHaveTextContent('아이디 또는 비밀번호가 맞지 않아요');
    expect(bar.querySelector('.infobar__title')).toBeNull();
    expect(bar.querySelector('.t-2')).toBeNull();
  });

  it('빈 화면은 짧은 이름을 보인다', () => {
    render(<Empty icon="history" title="통화 없음" />);

    expect(screen.getByText('통화 없음')).toBeInTheDocument();
  });

  it('불러오는 중임을 이름으로 알린다', () => {
    render(<Loader />);

    expect(screen.getByRole('status', { name: '불러오는 중' })).toBeInTheDocument();
  });
});
