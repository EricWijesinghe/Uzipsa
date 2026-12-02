import { failure, json, serverMessages, serverResponses } from '@desk/api/testing';
import { render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';
import { resizeWindow } from '../test-app';

import { receive, setUpCallDesk } from './test-call-view';
import { QUOTES } from './test-desk';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

interface RenderedDesk {
  readonly app: TestApp;
  readonly user: UserEvent;
}

async function renderDesk(): Promise<RenderedDesk> {
  const app = setUpCallDesk();
  render(app.element);
  await app.start();
  return { app, user: userEvent.setup() };
}

// 견본의 통화 101(광주 · 가브랜드 · 네이버)이 울리고 견적이 뜬 화면.
async function ringing(): Promise<RenderedDesk> {
  const desk = await renderDesk();
  await receive(desk.app, MY_CALLS, serverMessages.callRing);
  await within(pane()).findByText('401,280원');
  return desk;
}

function pane(): HTMLElement {
  return screen.getByRole('region', { name: '견적' });
}

function select(name: string): HTMLSelectElement {
  return within(pane()).getByRole<HTMLSelectElement>('combobox', { name });
}

function chosen(name: string): string {
  return select(name).selectedOptions[0]?.textContent ?? '';
}

// 서버에 물은 견적 조건들.
function asked(app: TestApp): Record<string, string>[] {
  return app.server.requests
    .filter((request) => request.path === QUOTES)
    .map((request) => Object.fromEntries(request.query));
}

async function lastAsked(app: TestApp, expected: Record<string, string>): Promise<void> {
  await waitFor(() => {
    expect(asked(app).at(-1)).toMatchObject(expected);
  });
}

describe('견적 칸', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  describe('통화 기준', () => {
    it('통화 탭이 열리면 그 통화의 지역 · 브랜드 · 유입 경로가 골라지고 "통화 기준"이라고 적는다', async () => {
      await ringing();

      expect(chosen('지역')).toBe('광주');
      expect(chosen('브랜드')).toBe('가브랜드');
      expect(chosen('유입 경로')).toBe('네이버');
      expect(within(pane()).getByText('통화 기준')).toBeInTheDocument();
      expect(within(pane()).queryByRole('button', { name: /통화 기준으로/ })).toBeNull();
    });

    it('조합을 바꾸면 "통화 기준으로" 단추가 생기고, 누르면 통화의 조합으로 돌아간다', async () => {
      const { app, user } = await ringing();

      await user.selectOptions(select('브랜드'), '나브랜드');
      await user.selectOptions(select('유입 경로'), '없음');

      expect(within(pane()).queryByText('통화 기준')).toBeNull();
      await lastAsked(app, { regionId: 'gwangju', brandId: '2' });
      expect(asked(app).at(-1)).not.toHaveProperty('inflowSourceId');

      await user.click(within(pane()).getByRole('button', { name: /통화 기준으로/ }));

      expect(chosen('브랜드')).toBe('가브랜드');
      expect(chosen('유입 경로')).toBe('네이버');
      expect(within(pane()).getByText('통화 기준')).toBeInTheDocument();
    });

    it('열린 통화가 없어도 견적을 낼 수 있다. 통화 기준 표시는 없다', async () => {
      const { app } = await renderDesk();

      expect(await within(pane()).findByText('401,280원')).toBeInTheDocument();
      expect(within(pane()).queryByText('통화 기준')).toBeNull();
      expect(asked(app).at(-1)).toStrictEqual({
        regionId: 'gwangju',
        brandId: '1',
        pyeong: '32',
        condition: 'NEW_BUILD',
        housingType: 'APARTMENT',
      });
    });

    it('고를 목록에 없는 지역(꺼 둔 지역)으로 온 통화는 그 이름으로 한 줄을 더해 보인다', async () => {
      const { app } = await renderDesk();
      const { payload } = serverMessages.callRing;

      await receive(app, MY_CALLS, {
        ...serverMessages.callRing,
        payload: { ...payload, regionId: 'region-9', regionName: '여수' },
      });

      expect(chosen('지역')).toBe('여수');
      await lastAsked(app, { regionId: 'region-9' });
    });
  });

  describe('입력', () => {
    it('평수를 숫자 상자에 치면 쉬었을 때 그 평수로 묻는다', async () => {
      const { app, user } = await ringing();
      const box = within(pane()).getByRole('textbox', { name: '평수' });

      await user.clear(box);
      await user.type(box, '59');

      expect(box).toHaveValue('59');
      await lastAsked(app, { pyeong: '59' });
    });

    it('자주 쓰는 평수 일곱 개가 있고, 누르면 그 평수가 들어간다. 지금 평수와 같은 것이 골라져 있다', async () => {
      const { app, user } = await ringing();
      const presets = within(screen.getByRole('radiogroup', { name: '자주 쓰는 평수' }));

      expect(presets.getAllByRole('radio').map((each) => each.textContent)).toStrictEqual([
        '24',
        '25',
        '32',
        '34',
        '42',
        '48',
        '59',
      ]);
      expect(presets.getByRole('radio', { name: '32' })).toBeChecked();

      await user.click(presets.getByRole('radio', { name: '48' }));

      expect(within(pane()).getByRole('textbox', { name: '평수' })).toHaveValue('48');
      await lastAsked(app, { pyeong: '48' });
    });

    it('평수를 지우면 견적을 비운다', async () => {
      const { user } = await ringing();

      await user.clear(within(pane()).getByRole('textbox', { name: '평수' }));

      await waitFor(() => {
        expect(pane().querySelector('.result__total')).toHaveTextContent(/^-$/);
      });
    });

    it('상태와 주거 형태를 고르면 그 조건으로 묻는다', async () => {
      const { app, user } = await ringing();
      const conditions = within(screen.getByRole('radiogroup', { name: '상태' }));
      const housing = within(screen.getByRole('radiogroup', { name: '주거 형태' }));

      expect(conditions.getAllByRole('radio').map((each) => each.textContent)).toStrictEqual([
        '신축 입주',
        '거주 중 · 이사 청소',
      ]);
      expect(housing.getAllByRole('radio').map((each) => each.textContent)).toStrictEqual([
        '아파트',
        '빌라 · 연립',
        '단독주택',
        '상가 · 사무실',
      ]);

      await user.click(conditions.getByRole('radio', { name: '거주 중 · 이사 청소' }));
      await user.click(housing.getByRole('radio', { name: '단독주택' }));

      await lastAsked(app, { condition: 'OCCUPIED', housingType: 'DETACHED_HOUSE' });
    });

    it('지역을 바꾸면 그 지역으로 묻는다', async () => {
      const { app, user } = await ringing();

      await user.selectOptions(select('지역'), '목포');

      expect(chosen('지역')).toBe('목포');
      await lastAsked(app, { regionId: 'mokpo', brandId: '1', inflowSourceId: '5' });
    });
  });

  describe('결과', () => {
    it('예상 견적 · 현장 편차 범위 · 산출 내역을 보인다', async () => {
      await ringing();
      const result = pane().querySelector('.result');

      expect(result?.querySelector('.result__total')).toHaveTextContent('401,280원');
      expect(result?.querySelector('.result__range')).toHaveTextContent('381,216원 ~ 433,382원');
      expect(result?.querySelector('.result__why')?.textContent).toBe(
        [
          '평당 기본12,000원',
          '구간 ~40평×0.95',
          '평당11,400원',
          '× 32평364,800원',
          '신축 입주×1',
          '아파트×1.1',
        ].join(''),
      );
    });

    it('상한이 없는 구간은 "마지막 구간"이라고 적는다', async () => {
      const { app } = await renderDesk();
      const { data } = serverResponses.quote;
      app.server.on('GET', QUOTES, () =>
        json(200, {
          ...serverResponses.quote,
          data: { ...data, quote: { ...data.quote, tierMaxPyeong: null } },
        }),
      );

      await receive(app, MY_CALLS, serverMessages.callRing);

      expect(await within(pane()).findByText('마지막 구간')).toBeInTheDocument();
    });

    it('견적을 복사한다', async () => {
      const { user } = await ringing();

      await user.click(within(pane()).getByRole('button', { name: '견적 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe(
        '[가브랜드] 광주 32평 · 신축 입주 · 아파트 · 예상 견적 401,280원',
      );
      expect(await screen.findByText('견적을 복사했어요')).toBeInTheDocument();
    });

    it('그 조합의 가격이 없으면 "가격 없음"과 어느 조합인지를 적는다. 복사 단추는 없다', async () => {
      const { app } = await renderDesk();
      app.server.on('GET', QUOTES, () => json(200, serverResponses.quoteUnavailable));

      await receive(app, MY_CALLS, serverMessages.callRing);
      const none = await within(pane()).findByRole('status');

      expect(none).toHaveTextContent('가격 없음광주 · 가브랜드 · 유입 경로 없음');
      expect(within(pane()).queryByRole('button', { name: '견적 복사' })).toBeNull();
    });

    it('받아 오지 못하면 알린다', async () => {
      const { app } = await renderDesk();
      app.server.on('GET', QUOTES, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      await receive(app, MY_CALLS, serverMessages.callRing);

      expect(await within(pane()).findByRole('alert')).toHaveTextContent(
        '견적을 불러오지 못했어요',
      );
    });
  });

  describe('같은 지역의 다른 조합', () => {
    it('줄은 유입 경로(없음은 마지막), 칸은 브랜드다. 지금 조합의 칸이 골라져 있고 가격이 없는 칸은 "-"다', async () => {
      await ringing();
      const table = within(pane()).getByRole('table');

      expect(pane().querySelector('.matrix__title')).toHaveTextContent('광주 다른 조합32평 · 원');
      expect(
        within(table)
          .getAllByRole('columnheader')
          .map((each) => each.textContent),
      ).toStrictEqual(['유입 경로', '가브랜드', '나브랜드']);
      expect(
        within(table)
          .getAllByRole('rowheader')
          .map((each) => each.textContent),
      ).toStrictEqual(['네이버', '없음']);
      const cells = within(table).getAllByRole('button');

      expect(cells.map((cell) => cell.textContent)).toStrictEqual([
        '401,28011,400/평',
        '367,84010,450/평',
      ]);
      expect(cells.map((cell) => cell.getAttribute('aria-pressed'))).toStrictEqual([
        'true',
        'false',
      ]);
      expect(within(table).getAllByLabelText('가격 없음')).toHaveLength(2);
    });

    it('칸을 누르면 그 브랜드 · 유입 경로로 바뀐다', async () => {
      const { app, user } = await ringing();

      await user.click(
        within(within(pane()).getByRole('table')).getByRole('button', { name: /367,840/ }),
      );

      expect(chosen('브랜드')).toBe('나브랜드');
      expect(chosen('유입 경로')).toBe('없음');
      await lastAsked(app, { regionId: 'gwangju', brandId: '2' });

      await user.click(
        within(within(pane()).getByRole('table')).getByRole('button', { name: /401,280/ }),
      );

      expect(chosen('브랜드')).toBe('가브랜드');
      expect(chosen('유입 경로')).toBe('네이버');
      await lastAsked(app, { regionId: 'gwangju', brandId: '1', inflowSourceId: '5' });
    });

    it('그 지역에 가격이 하나도 없으면 표가 없다', async () => {
      const { app } = await renderDesk();
      app.server.on('GET', QUOTES, () => json(200, serverResponses.quoteUnavailable));

      await receive(app, MY_CALLS, serverMessages.callRing);
      await within(pane()).findByRole('status');

      expect(within(pane()).queryByRole('table')).toBeNull();
    });
  });

  describe('통화 탭마다 따로', () => {
    it('다른 통화를 보다 돌아오면 넣었던 평수와 조건이 남아 있다', async () => {
      const { app, user } = await ringing();
      await user.click(
        within(screen.getByRole('radiogroup', { name: '자주 쓰는 평수' })).getByRole('radio', {
          name: '59',
        }),
      );
      await user.click(screen.getByRole('radio', { name: '거주 중 · 이사 청소' }));

      await receive(app, MY_CALLS, serverMessages.callRingBare);

      expect(within(pane()).getByRole('textbox', { name: '평수' })).toHaveValue('32');
      expect(screen.getByRole('radio', { name: '신축 입주' })).toBeChecked();

      await user.click(screen.getAllByRole('tab')[0] ?? pane());

      expect(within(pane()).getByRole('textbox', { name: '평수' })).toHaveValue('59');
      expect(screen.getByRole('radio', { name: '거주 중 · 이사 청소' })).toBeChecked();
    });
  });

  it('창이 좁아 떠서 열렸을 때는 닫는 단추가 있다', async () => {
    const { user } = await renderDesk();

    expect(within(pane()).queryByRole('button', { name: '견적 닫기' })).toBeNull();

    resizeWindow(800);
    await user.click(screen.getByRole('button', { name: '견적' }));
    await user.click(within(pane()).getByRole('button', { name: '견적 닫기' }));

    expect(screen.getByRole('button', { name: '견적' })).toHaveAttribute('aria-pressed', 'false');
  });
});
