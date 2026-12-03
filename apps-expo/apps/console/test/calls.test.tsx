import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { AccessibilityInfo } from 'react-native';

import { GlassProvider } from '@uzipsa/ui/src/glass';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import CallDeskScreen, { numberLine, ringUrl } from '../src/screens/call-desk';
import { CallStatsView, percent, talkTime } from '../src/screens/call-stats';
import CallsScreen, { LIVE_ROW, callLine, callerText, liveRowHeight, ringLine } from '../src/screens/calls';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('../src/files', () => ({ pickFile: async () => null, saveBlob: () => undefined }));

const ON = { features: { call_desk: true }, viewer_is_developer: false };
const CALL = {
  id: 7,
  caller: '01022223333',
  virtual_number: '05011112222',
  brand_name: '도다청소',
  region_name: '광주',
  district: '북구',
  inflow_source_name: '네이버',
  status: 'ringing',
  started_at: '2026-12-01T05:00:00Z',
  connected_at: null,
  answered_by_name: null,
  memo: '견적 문의',
  memo_revision: 2,
  earlier_calls: 3,
  at_my_desk: true,
  rings: [{ phone_id: 1, label: '1번', number: '07012345678', staff_name: '김상담', rang_at: '2026-12-01T05:00:01Z' }],
};
const DETAIL = {
  ...CALL,
  memo_history: [
    { revision: 2, body: '견적 문의', written_by: 'me', written_by_name: '김상담', written_at: '2026-12-01T05:01:00Z' },
    { revision: 1, body: '첫 메모', written_by: 'me', written_by_name: '김상담', written_at: '2026-12-01T05:00:30Z' },
  ],
};
const MEASURE = {
  id: null,
  name: null,
  received: 10,
  answered: 6,
  missed: 4,
  answer_rate: 0.6,
  avg_talk_sec: 65,
  total_talk_sec: 390,
  leads: 8,
  booked: 2,
  revenue: 500000,
};

describe('call desk helpers', () => {
  it('list the call rows only while the switch is on, keyphones for admins only', () => {
    const slugs = (role: string, f?: Record<string, boolean>) =>
      groupsFor(role, f).flatMap((g) => g.sections.map((x) => x.slug));
    expect(slugs('staff_admin')).not.toContain('calls');
    expect(slugs('staff_consultant', { call_desk: true })).toContain('calls');
    expect(slugs('staff_consultant', { call_desk: true })).not.toContain('call-desk');
    expect(slugs('staff_admin', { call_desk: true })).toContain('call-desk');
    expect(findSection('calls', 'staff_consultant')?.label).toBe('clTitle');
  });

  it('describe a call, its rings and the caller', () => {
    expect(callLine(CALL)).toBe('도다청소 · 광주 북구 · 네이버 · 050-1111-2222');
    expect(callLine({ ...CALL, brand_name: null, district: null, virtual_number: null })).toBe('광주 · 네이버');
    expect(ringLine([...CALL.rings, { ...CALL.rings[0]!, label: '', staff_name: null }])).toBe(
      '1번 김상담 → 070-1234-5678',
    );
    expect(callerText(t, null)).toBe(t('clWithheld'));
    expect(callerText(t, '01022223333')).toBe('010-2222-3333');
  });

  it('grow board rows with the font scale, never below the base height', () => {
    expect(liveRowHeight(1)).toBe(LIVE_ROW);
    expect(liveRowHeight(0.85)).toBe(LIVE_ROW);
    expect(liveRowHeight(2)).toBe(LIVE_ROW * 2);
  });

  it('read rates, talk time and 050 mappings', () => {
    expect(percent(0.625)).toBe('63%');
    expect(talkTime(t, 65)).toBe(t('clMinSec', { m: 1, s: 5 }));
    expect(talkTime(t, 42)).toBe(t('clSeconds', { n: 42 }));
    const names = {
      brands: new Map([[1, '도다']]),
      sources: new Map([[2, '네이버']]),
      regions: new Map([['gj', '광주']]),
    };
    const v = {
      number: '05011112222',
      brand_id: 1,
      region_code: 'gj',
      district: '북구',
      inflow_source_id: 2,
      memo: '',
      active: true,
      mapped: true,
    };
    expect(numberLine(v, names, '설정 필요')).toBe('도다 · 광주 북구 · 네이버');
    expect(numberLine({ ...v, inflow_source_id: null, mapped: false }, names, '설정 필요')).toBe(
      '설정 필요 · 도다 · 광주 북구',
    );
    expect(ringUrl('https://x.kr/v1/webhooks/centrex/ring.html', 'a+b')).toBe(
      'https://x.kr/v1/webhooks/centrex/ring.html?t=a%2Bb',
    );
  });
});

describe('call desk screens', () => {
  it('say the desk is off instead of loading', async () => {
    const { calls } = await mount(<CallsScreen />, { 'GET /v1/admin/features': { features: {} } }, 'staff_consultant');
    expect(await screen.findByText(t('clOff'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/calls/live')).toHaveLength(0);
  });

  it('show a live call and save its memo against the revision it was opened at', async () => {
    let conflict = false;
    const newer = { ...DETAIL, memo: '다른 분 메모', memo_revision: 3 };
    const { calls } = await mount(
      <CallsScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/calls/live': { items: [CALL] },
        'GET /v1/admin/call-desk/phones': { items: [{ id: 1, number: '07012345678', label: '1번', staff_id: 'me' }] },
        'GET /v1/admin/calls/7': () => ({ body: conflict ? newer : DETAIL }),
        'PUT /v1/admin/calls/7/memo': () => (conflict ? fail(409, 'memo_changed')() : { body: DETAIL }),
      },
      'staff_consultant',
    );
    expect(await screen.findByText('010-2222-3333')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('clMyDesk', { phones: '1번 070-1234-5678' }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('clOpen') }));
    expect(await screen.findByText('첫 메모')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('clMemo')), '견적 문의, 내일 다시 전화');
    await fireEvent.press(await screen.findByRole('button', { name: t('clMemoSave') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/calls/7/memo')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/calls/7/memo')[0]?.body).toEqual({
      body: '견적 문의, 내일 다시 전화',
      revision: 2,
    });
    conflict = true;
    await fireEvent.changeText(screen.getByLabelText(t('clMemo')), '내 메모');
    await fireEvent.press(await screen.findByRole('button', { name: t('clMemoSave') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/calls/7/memo')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/calls/7/memo')[1]?.body).toEqual({ body: '내 메모', revision: 2 });
    expect(await screen.findByText(t('clMemoChanged'))).toBeTruthy();
    // Their text shows, the draft stays, and the next save starts from their revision instead of failing again.
    expect(await screen.findByText(t('clMemoNewer', { memo: '다른 분 메모' }))).toBeTruthy();
    expect(screen.getByLabelText(t('clMemo')).props.value).toBe('내 메모');
    conflict = false;
    await fireEvent.press(await screen.findByRole('button', { name: t('clMemoSave') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/calls/7/memo')).toHaveLength(3));
    expect(sent(calls, 'PUT /v1/admin/calls/7/memo')[2]?.body).toEqual({ body: '내 메모', revision: 3 });
    expect(await screen.findByText(t('clMemoSaved'))).toBeTruthy();
  });

  it('correct the brand and who answered a call', async () => {
    const { calls } = await mount(
      <CallsScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/calls/live': { items: [CALL] },
        'GET /v1/admin/call-desk/phones': { items: [] },
        'GET /v1/admin/calls/7': { ...DETAIL, rings: [{ ...CALL.rings[0], staff_id: 's1' }] },
        'GET /v1/admin/call-desk/numbers': {
          items: [],
          brands: [
            { id: 1, name: '도다청소' },
            { id: 2, name: '우집사' },
          ],
          sources: [],
          regions: [],
        },
        'PUT /v1/admin/calls/7/attribution': DETAIL,
      },
      'staff_consultant',
    );
    await fireEvent.press(await screen.findByRole('button', { name: t('clOpen') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('clFix') }));
    await fireEvent.press(await screen.findByRole('button', { name: '우집사' }));
    await fireEvent.press(screen.getByRole('button', { name: '김상담' }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/calls/7/attribution')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/calls/7/attribution')[0]?.body).toEqual({ brand_id: 2, answered_by: 's1' });
  });

  it('fade the call panel and the tab body out under reduce motion instead of cutting them', async () => {
    jest.spyOn(AccessibilityInfo, 'isReduceMotionEnabled').mockResolvedValue(true);
    await mount(
      <GlassProvider>
        <CallsScreen />
      </GlassProvider>,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/calls/live': { items: [CALL] },
        'GET /v1/admin/call-desk/phones': { items: [] },
        'GET /v1/admin/calls/7': DETAIL,
        'GET /v1/admin/calls': { items: [], next: null },
      },
      'staff_consultant',
    );
    await fireEvent.press(await screen.findByRole('button', { name: t('clOpen') }));
    expect(await screen.findByText('첫 메모')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('close') }));
    // Still there while it fades, then gone.
    expect(screen.getByText('첫 메모')).toBeTruthy();
    await waitFor(() => expect(screen.queryByText('첫 메모')).toBeNull());
    await fireEvent.press(screen.getByRole('button', { name: t('clTabLog') }));
    expect(screen.getByText(t('clLiveTitle'))).toBeTruthy();
    expect(await screen.findByText(t('clLogEmpty'))).toBeTruthy();
    expect(screen.queryByText(t('clLiveTitle'))).toBeNull();
    jest.restoreAllMocks();
  });

  it('filter the call log by result', async () => {
    const { calls } = await mount(
      <CallsScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/calls/live': { items: [] },
        'GET /v1/admin/calls': { items: [{ ...CALL, status: 'missed' }], next: null },
      },
      'staff_consultant',
    );
    await fireEvent.press(await screen.findByRole('button', { name: t('clTabLog') }));
    expect(await screen.findByText('010-2222-3333')).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/calls')[0]?.query).toBe('');
    await fireEvent.press(screen.getByRole('button', { name: t('clMissed') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/calls').at(-1)?.query).toBe('?status=missed'));
  });

  it('count calls without orders while the CLEANUS key is missing', async () => {
    const stats = {
      from: '2026-11-25',
      to: '2026-12-01',
      attribution: false,
      total: MEASURE,
      by_staff: [{ ...MEASURE, id: 's1', name: '김상담' }],
      by_source: [MEASURE],
      by_brand: [],
      by_number: [],
      by_hour: [],
    };
    await mount(<CallStatsView />, { 'GET /v1/admin/calls/stats': stats }, 'staff_consultant');
    expect(await screen.findByText('김상담')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('clNoBridge'))).toBeTruthy();
    expect(screen.getByText(t('clNoSource'))).toBeTruthy();
    expect(screen.queryByText(t('clBooked'))).toBeNull();
  });

  it('add a keyphone and show its ring address once', async () => {
    const { calls } = await mount(<CallDeskScreen />, {
      'GET /v1/admin/features': ON,
      'GET /v1/admin/call-desk/phones': { items: [] },
      'GET /v1/admin/staff': [],
      'GET /v1/admin/call-desk/numbers': { items: [], brands: [], sources: [], regions: [] },
      'GET /v1/admin/call-desk/cards': {
        cards: [],
        webhooks: { centrex_ring: 'https://x.kr/v1/webhooks/centrex/ring.html' },
      },
      'POST /v1/admin/call-desk/phones': {
        phone: { id: 1, number: '07012345678', label: '1번', staff_id: null, active: true, password_set: false },
        callback_token: 'tok',
      },
    });
    expect(await screen.findByText(t('cdNoPhones'))).toBeTruthy();
    expectAccessiblePressables();
    // Adding waits for the ring address, so the one-time token is never shown without it.
    expect(await screen.findByText('centrex_ring · https://x.kr/v1/webhooks/centrex/ring.html')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cdPhoneNumber')), '070-1234-5678');
    await fireEvent.changeText(screen.getAllByLabelText(t('cdPhoneLabel'))[0]!, '1번');
    await fireEvent.press(screen.getByRole('button', { name: t('cdPhoneAdd') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/call-desk/phones')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/call-desk/phones')[0]?.body).toEqual({ number: '070-1234-5678', label: '1번' });
    expect(await screen.findByText('https://x.kr/v1/webhooks/centrex/ring.html?t=tok')).toBeTruthy();
  });
});
