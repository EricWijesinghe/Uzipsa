import { formatWhen } from '@desk/ui';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import { ConnectionCard, PopupCardView } from './PopupCard';
import { card, LAST_CALL_AT, SERVER_NOW } from './test-popup';

import type { PopupCard } from '../../../shared/popup';

function show(shown: PopupCard): void {
  render(
    <PopupCardView
      card={shown}
      now={SERVER_NOW.getTime()}
      leaving={false}
      onOpen={() => undefined}
      onClose={() => undefined}
    />,
  );
}

function popup(): HTMLElement {
  return screen.getByRole('alertdialog');
}

function head(shown: HTMLElement): string {
  return shown.querySelector('.popup__head')?.textContent ?? '';
}

describe('알림창 카드', () => {
  it('브랜드 · 지역 · 구를 제목으로, 유입 경로 · 050 · 번호 · 몇 번째 문의인지를 그 아래에 보인다', () => {
    show(card(101));
    const shown = popup();

    expect(shown).toHaveAccessibleName('가브랜드 광주');
    expect(shown.querySelector('.popup__hero')).toHaveTextContent('가브랜드광주북구');
    expect(shown.querySelector('.popup__sub')).toHaveTextContent('네이버0507-1234-5678');
    expect(shown.querySelector('.popup__caller')).toHaveTextContent('010-1234-56782번째 문의');
  });

  it('같은 번호로 마지막에 온 통화 한 건을 언제 · 결과 · 받은 사람 · 메모로 보인다', () => {
    show(card(101));
    const last = popup().querySelector('.popup__last');

    expect(last?.querySelector('.popup__last-top')?.textContent).toBe(
      `${formatWhen(LAST_CALL_AT, SERVER_NOW)}받음김상담`,
    );
    expect(last?.querySelector('.popup__memo')).toHaveTextContent('32평 견적 안내');
  });

  it('처음 온 번호는 "첫 문의"이고 지난 통화가 없다', () => {
    show(card(101, { previousCallCount: 0, lastCall: null }));

    expect(popup().querySelector('.popup__caller')).toHaveTextContent('010-1234-5678첫 문의');
    expect(popup().querySelector('.popup__last')).toBeNull();
  });

  it('모르는 050 으로 온 번호를 숨긴 전화는 "브랜드 미확인 · 지역 모름 · 발신번호 표시 제한"이다', () => {
    show(
      card(104, {
        brandName: null,
        regionName: null,
        district: null,
        inflowSourceName: null,
        virtualNumber: null,
        callerNumber: null,
        previousCallCount: 0,
        lastCall: null,
      }),
    );
    const shown = popup();

    expect(shown).toHaveAccessibleName('전화');
    expect(shown.querySelector('.popup__hero')).toHaveTextContent('브랜드 미확인지역 모름');
    expect(shown.querySelector('.popup__sub')).toBeEmptyDOMElement();
    expect(shown.querySelector('.popup__caller')).toHaveTextContent('발신번호 표시 제한');
  });

  it('지역은 아는데 유입 경로를 모르면 "유입 경로 없음"이라고 적는다', () => {
    show(card(101, { inflowSourceName: null }));

    expect(popup().querySelector('.popup__sub')).toHaveTextContent('유입 경로 없음0507-1234-5678');
  });

  describe('상태', () => {
    it('울리는 중에는 몇 초째인지와 내 자리를 보인다', () => {
      show(card(101));

      expect(popup()).toHaveAttribute('data-status', 'RINGING');
      expect(head(popup())).toBe('울리는 중00:06· 자리 2');
    });

    it.each([
      ['PASSED', '자리 3 · 박상담', '넘어감 · 자리 3 · 박상담· 자리 2'],
      ['PASSED', null, '넘어감· 자리 2'],
      ['ANSWERED', '김상담', '받음 · 김상담· 자리 2'],
      ['ANSWERED', '휴대폰', '받음 · 휴대폰· 자리 2'],
      ['ANSWERED', null, '받음· 자리 2'],
      ['MISSED', null, '부재중· 자리 2'],
      ['UNKNOWN', null, '결과 미확인· 자리 2'],
    ] as const)('%s(%s) 이면 머리 줄은 "%s"', (status, statusDetail, expected) => {
      show(card(101, { status, statusDetail }));

      expect(popup()).toHaveAttribute('data-status', status);
      expect(head(popup())).toBe(expected);
    });

    it('통화 중에는 받은 때부터 몇 초째인지를 보인다', () => {
      show(card(101, { status: 'TALKING', talkingSince: SERVER_NOW.getTime() - 4000 }));

      expect(popup()).toHaveAttribute('data-status', 'TALKING');
      expect(head(popup())).toBe('통화 중00:04· 자리 2');
    });

    it('내가 당겨받은 전화는 "당겨받음 · 통화 중"이다', () => {
      show(
        card(101, { status: 'TALKING', talkingSince: SERVER_NOW.getTime() - 4000, pickedUp: true }),
      );

      expect(head(popup())).toBe('당겨받음 · 통화 중00:04· 자리 2');
    });

    it('다른 자리가 당겨받은 전화는 누가 받았는지를 보이고 넘어간 전화와 같은 모양이다', () => {
      show(card(101, { status: 'TAKEN', statusDetail: '자리 3 · 박상담' }));

      expect(popup()).toHaveAttribute('data-status', 'PASSED');
      expect(head(popup())).toBe('다른 자리에서 당겨받음 · 자리 3 · 박상담· 자리 2');
    });
  });

  it('누르면 열라고, 닫기를 누르면 닫으라고 알린다. 닫는 중인 카드는 표시가 붙는다', () => {
    const onOpen = vi.fn<() => void>();
    const onClose = vi.fn<() => void>();
    render(
      <PopupCardView
        card={card(101)}
        now={SERVER_NOW.getTime()}
        leaving
        onOpen={onOpen}
        onClose={onClose}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: '상담 화면에서 열기' }));
    fireEvent.click(screen.getByRole('button', { name: '알림창 닫기' }));

    expect(onOpen).toHaveBeenCalledOnce();
    expect(onClose).toHaveBeenCalledOnce();
    expect(popup()).toHaveAttribute('data-leaving', 'true');
  });
});

describe('연결 끊김 한 줄', () => {
  it('"서버 연결 끊김"과 다시 연결 · 닫기 단추가 있다', () => {
    const onRetry = vi.fn<() => void>();
    const onClose = vi.fn<() => void>();
    render(<ConnectionCard leaving={false} onRetry={onRetry} onClose={onClose} />);

    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김다시 연결');

    fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));
    fireEvent.click(screen.getByRole('button', { name: '알림창 닫기' }));

    expect(onRetry).toHaveBeenCalledOnce();
    expect(onClose).toHaveBeenCalledOnce();
  });
});
