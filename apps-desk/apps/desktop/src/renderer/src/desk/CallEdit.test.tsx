import { failure, serverMessages, serverResponses, success } from '@desk/api/testing';
import { render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { bodyField, callView, receive, settle, setUpCallDesk } from './test-call-view';
import { BRAND_LIST, CALLS, USER_LIST } from './test-desk';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

const BRAND_104 = '/v1/desk/calls/104/brand';
const ANSWERED_BY_101 = '/v1/desk/calls/101/answered-by';
// 번호를 숨기고 건, 어느 브랜드 것인지 모르는 050 으로 온 전화(104)의 상세.
const UNBRANDED = { ...serverResponses.callDetailBare.data, callId: 104 };
const ANSWERED = serverResponses.callDetail.data;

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

function hero(): Element | null {
  return callView().querySelector('.ident__hero');
}

function sent(app: TestApp, path: string): unknown[] {
  return app.server.requests
    .filter((request) => request.method === 'PUT' && request.path === path)
    .map((request) => request.body);
}

// 브랜드를 모르는 전화(104)가 울리는 화면. 브랜드를 정하면 서버가 받아 준다.
async function unbrandedRinging(): Promise<RenderedDesk> {
  const desk = await renderDesk();
  desk.app.server.on('PUT', BRAND_104, (request) =>
    success({ ...UNBRANDED, brandId: bodyField(request.body, 'brandId'), brandName: '나브랜드' }),
  );
  await receive(desk.app, MY_CALLS, serverMessages.callRingBare);
  return desk;
}

// 김상담이 받고 끝난 통화(101)를 지난 통화로 연 화면. 받은 사람을 고치면 서버가 받아 준다.
async function answeredPast(): Promise<RenderedDesk> {
  const desk = await renderDesk();
  desk.app.server.on('PUT', ANSWERED_BY_101, () =>
    success({
      ...ANSWERED,
      answeredByUserId: '00000000-0000-7000-8000-000000000003',
      answeredByName: '박상담',
      answeredBySource: 'MANUAL',
    }),
  );
  await desk.user.click(screen.getByRole('button', { name: /010-1234-5678/ }));
  await settle();
  return desk;
}

describe('브랜드 정하기', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('브랜드를 모르는 통화는 제목 자리의 단추로 정한다. 고르면 서버에 보내고 제목이 바뀌고 알린다', async () => {
    const { app, user } = await unbrandedRinging();

    await user.click(within(callView()).getByRole('button', { name: '브랜드 정하기' }));
    const brands = await screen.findAllByRole('menuitem');

    expect(brands.map((brand) => brand.textContent)).toStrictEqual(['가브랜드', '나브랜드']);

    await user.click(screen.getByRole('menuitem', { name: '나브랜드' }));

    expect(await screen.findByText('브랜드를 나브랜드로 정했어요')).toBeInTheDocument();
    expect(sent(app, BRAND_104)).toStrictEqual([{ brandId: 2 }]);
    expect(hero()).toHaveTextContent('나브랜드지역 모름');
    expect(within(callView()).queryByRole('button', { name: '브랜드 정하기' })).toBeNull();
  });

  it('"더 보기"에서도 정한다. 누르면 메뉴가 브랜드 목록으로 바뀐다', async () => {
    const { app, user } = await unbrandedRinging();

    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await user.click(await screen.findByRole('menuitem', { name: '브랜드 정하기' }));
    await user.click(await screen.findByRole('menuitem', { name: '가브랜드' }));

    expect(await screen.findByText('브랜드를 가브랜드로 정했어요')).toBeInTheDocument();
    expect(sent(app, BRAND_104)).toStrictEqual([{ brandId: 1 }]);
  });

  it('지난 통화에서도 정한다. 오늘 목록의 그 줄이 바뀌도록 목록을 다시 받는다', async () => {
    const { app, user } = await renderDesk();
    const detail = { ...UNBRANDED, callId: 103, status: 'MISSED' };
    app.server.on('GET', '/v1/desk/calls/103', () => success(detail));
    app.server.on('PUT', '/v1/desk/calls/103/brand', () =>
      success({ ...detail, brandId: 1, brandName: '가브랜드', brandSource: 'MANUAL' }),
    );
    await user.click(screen.getByRole('button', { name: /번호 표시 제한/ }));
    await settle();
    const listed = app.server.count('GET', CALLS);

    await user.click(within(callView()).getByRole('button', { name: '브랜드 정하기' }));
    await user.click(await screen.findByRole('menuitem', { name: '가브랜드' }));

    expect(await screen.findByText('브랜드를 가브랜드로 정했어요')).toBeInTheDocument();
    expect(hero()).toHaveTextContent('가브랜드지역 모름');
    await waitFor(() => {
      expect(app.server.count('GET', CALLS)).toBe(listed + 1);
    });
  });

  it('브랜드를 아는 통화에는 정하는 단추도 메뉴 항목도 없다', async () => {
    const { app, user } = await renderDesk();
    await receive(app, MY_CALLS, serverMessages.callRing);

    expect(within(callView()).queryByRole('button', { name: '브랜드 정하기' })).toBeNull();

    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await screen.findByRole('menu');

    expect(screen.queryByRole('menuitem', { name: '브랜드 정하기' })).toBeNull();
  });

  it('메뉴를 펼칠 때 목록을 다시 받는다 — 그 사이 생긴 브랜드가 보인다', async () => {
    const { app, user } = await unbrandedRinging();
    app.server.on('GET', BRAND_LIST, () => success([{ id: 3, name: '다브랜드' }]));

    await user.click(within(callView()).getByRole('button', { name: '브랜드 정하기' }));

    expect(await screen.findByRole('menuitem', { name: '다브랜드' })).toBeInTheDocument();
  });

  it('목록을 아직 못 받았으면 단추가 꺼져 있다', async () => {
    const app = setUpCallDesk();
    app.server.on('GET', BRAND_LIST, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await app.start();

    await receive(app, MY_CALLS, serverMessages.callRingBare);

    expect(within(callView()).getByRole('button', { name: '브랜드 정하기' })).toBeDisabled();
  });

  it('서버가 받아 주지 않으면 까닭을 알리고 그대로 둔다', async () => {
    const { app, user } = await unbrandedRinging();
    app.server.on('PUT', BRAND_104, () => failure(409, 'BRAND_INACTIVE'));

    await user.click(within(callView()).getByRole('button', { name: '브랜드 정하기' }));
    await user.click(await screen.findByRole('menuitem', { name: '나브랜드' }));

    expect(await screen.findByText('사용 중지된 브랜드예요')).toBeInTheDocument();
    expect(within(callView()).getByRole('button', { name: '브랜드 정하기' })).toBeInTheDocument();
  });
});

describe('받은 사람 고치기', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('지난 통화의 "고치기"를 누르면 사용 중인 사람들이 뜨고, 지금 받은 사람에 표시가 붙는다', async () => {
    const { user } = await answeredPast();

    await user.click(within(callView()).getByRole('button', { name: '고치기' }));
    const people = await screen.findAllByRole('menuitemradio');

    // 그만둔 이상담은 고를 수 없다.
    expect(people.map((person) => person.textContent)).toStrictEqual(['김상담', '박상담']);
    expect(screen.getByRole('menuitemradio', { name: '김상담' })).toBeChecked();
    expect(screen.getByRole('menuitemradio', { name: '박상담' })).not.toBeChecked();
  });

  it('고르면 서버에 보내고, 통화 정보와 상태 줄이 바뀌고 알린다', async () => {
    const { app, user } = await answeredPast();

    await user.click(within(callView()).getByRole('button', { name: '고치기' }));
    await user.click(await screen.findByRole('menuitemradio', { name: '박상담' }));

    expect(await screen.findByText('받은 사람을 박상담으로 고쳤어요')).toBeInTheDocument();
    expect(sent(app, ANSWERED_BY_101)).toStrictEqual([
      { userId: '00000000-0000-7000-8000-000000000003' },
    ]);
    expect(callView().querySelector('.dl')).toHaveTextContent(/^받은 사람박상담고치기/);
    expect(callView().querySelector('.cmdbar__status')).toHaveTextContent(/박상담$/);
  });

  it('끝난 울림 카드에서는 "더 보기"로 고친다. 카드에는 이름만 오므로 이름으로 표시를 붙인다', async () => {
    const { app, user } = await renderDesk();
    app.server.on('PUT', ANSWERED_BY_101, () =>
      success({
        ...ANSWERED,
        answeredByUserId: '00000000-0000-7000-8000-000000000003',
        answeredByName: '박상담',
      }),
    );
    await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callEnded);

    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await user.click(await screen.findByRole('menuitem', { name: '받은 사람 고치기' }));

    expect(await screen.findByRole('menuitemradio', { name: '김상담' })).toBeChecked();

    await user.click(screen.getByRole('menuitemradio', { name: '박상담' }));

    expect(await screen.findByText('받은 사람을 박상담으로 고쳤어요')).toBeInTheDocument();
    expect(sent(app, ANSWERED_BY_101)).toStrictEqual([
      { userId: '00000000-0000-7000-8000-000000000003' },
    ]);
    expect(callView().querySelector('.cmdbar__status')).toHaveTextContent('받음박상담');
  });

  it('받지 않은 통화와 아직 울리는 통화에는 없다', async () => {
    const { app, user } = await renderDesk();
    await receive(app, MY_CALLS, serverMessages.callRing);

    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await screen.findByRole('menu');

    expect(screen.queryByRole('menuitem', { name: '받은 사람 고치기' })).toBeNull();

    await user.keyboard('{Escape}');
    await receive(app, MY_CALLS, serverMessages.callRingBare, serverMessages.callEndedMissed);
    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await screen.findByRole('menu');

    expect(screen.queryByRole('menuitem', { name: '받은 사람 고치기' })).toBeNull();
  });

  it('같은 이름이 둘이면 누가 받았는지 알 수 없어서 표시를 붙이지 않는다', async () => {
    const { app, user } = await renderDesk();
    app.server.on('GET', USER_LIST, () =>
      success([
        { id: '00000000-0000-7000-8000-000000000002', name: '김상담', active: true },
        { id: '00000000-0000-7000-8000-000000000005', name: '김상담', active: true },
      ]),
    );
    app.desk.lookups.refresh();
    await receive(app, MY_CALLS, serverMessages.callRing, serverMessages.callEnded);

    await user.click(within(callView()).getByRole('button', { name: '더 보기' }));
    await user.click(await screen.findByRole('menuitem', { name: '받은 사람 고치기' }));
    const people = await screen.findAllByRole('menuitemradio');

    expect(people).toHaveLength(2);
    expect(people.every((person) => person.getAttribute('aria-checked') === 'false')).toBe(true);
  });

  it('서버가 받아 주지 않으면 까닭을 알리고 그대로 둔다', async () => {
    const { app, user } = await answeredPast();
    app.server.on('PUT', ANSWERED_BY_101, () => failure(400, 'ANSWERED_BY_NOT_ALLOWED'));

    await user.click(within(callView()).getByRole('button', { name: '고치기' }));
    await user.click(await screen.findByRole('menuitemradio', { name: '박상담' }));

    expect(
      await screen.findByText('승인된 적 없는 사람은 받은 사람으로 고를 수 없어요'),
    ).toBeInTheDocument();
    expect(callView().querySelector('.dl')).toHaveTextContent(/^받은 사람김상담고치기/);
  });
});
