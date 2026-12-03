import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { BookingOffice } from '@uzipsa/api';
import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor, isGated } from '../src/nav';
import { OfficePanel, officeChanged } from '../src/screens/booking-office';
import PhoneOrdersScreen, { emptyForm, phoneOrderBody, tomorrowKst } from '../src/screens/phone-orders';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const LISTS = {
  brands: [
    { id: 1, name: '우집사', color: null, active: true },
    { id: 2, name: '옛 브랜드', color: null, active: false },
  ],
  sources: [{ id: 5, name: '네이버', color: null, active: true }],
  tags: [
    { id: 7, name: 'VIP', color: '#FF3B30', active: true },
    { id: 8, name: '끈 태그', color: '#8E8E93', active: false },
  ],
};

const filled = { ...emptyForm('2026-12-24'), phone: '010-1234-5678', service: 'sofa', road: '서울 강남구 테헤란로 1' };

describe('phone order form', () => {
  it('builds the body the server takes and names the first field to fix', () => {
    expect(phoneOrderBody({ ...filled, phone: '02-123-4567' })).toEqual({ error: 'phnErrPhone' });
    expect(phoneOrderBody({ ...filled, phone: '+82 10-1234-5678' })).toEqual({
      body: expect.objectContaining({ phone: '01012345678' }),
    });
    expect(phoneOrderBody({ ...filled, phone: '+82 010 1234 5678' })).toEqual({
      body: expect.objectContaining({ phone: '01012345678' }),
    });
    expect(phoneOrderBody({ ...filled, service: '' })).toEqual({ error: 'phnErrService' });
    expect(phoneOrderBody({ ...filled, date: '24/12/2026' })).toEqual({ error: 'phnErrDate' });
    expect(phoneOrderBody({ ...filled, hour: '24' })).toEqual({ error: 'phnErrHour' });
    expect(phoneOrderBody({ ...filled, road: ' ' })).toEqual({ error: 'phnErrAddress' });
    expect(phoneOrderBody({ ...filled, area: '0' })).toEqual({ error: 'phnErrArea' });
    expect(phoneOrderBody({ ...filled, area: 'abc' })).toEqual({ error: 'phnErrArea' });
    expect(phoneOrderBody({ ...filled, estimate: '12만' })).toEqual({ error: 'phnErrEstimate' });
    expect(phoneOrderBody({ ...filled, area: '32.5', estimate: '250,000', house: 'new', tags: [7] })).toEqual({
      body: expect.objectContaining({
        phone: '01012345678',
        start_hour: 10,
        area_pyeong: 32.5,
        estimate: 250000,
        house_state: 'new',
        time_slot: null,
        tag_ids: [7],
      }),
    });
  });

  it('opens on tomorrow in Korea, even late in the Korean evening', () => {
    // 2026-12-01 23:30 KST is 14:30 UTC.
    expect(tomorrowKst(new Date('2026-12-01T14:30:00Z'))).toBe('2026-12-02');
    expect(tomorrowKst(new Date('2026-12-01T15:30:00Z'))).toBe('2026-12-03');
  });

  it('counts a changed tag set, not a reordered one', () => {
    const read = {
      brand_id: 1,
      inflow_source_id: null,
      channel: 'phone' as const,
      stage: null,
      version: 0,
      tag_ids: [7, 8],
      notes: [],
    };
    expect(officeChanged(read, 1, null, [8, 7])).toBe(false);
    expect(officeChanged(read, 1, null, [7])).toBe(true);
    expect(officeChanged(read, null, null, [7, 8])).toBe(true);
  });
});

describe('nav', () => {
  it('shows 전화 주문 only while its switch is on', () => {
    const slugs = (f?: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((s) => s.slug));
    expect(slugs()).not.toContain('phone-orders');
    expect(slugs({ phone_orders: false })).not.toContain('phone-orders');
    // last, so its arrival once the switches load pushes no row down
    expect(slugs({ phone_orders: true }).at(-1)).toBe('phone-orders');
    expect(findSection('phone-orders', 'staff_consultant', { phone_orders: true })?.label).toBe('phnTitle');
    expect(isGated('phone-orders')).toBe(true);
    expect(isGated('inbox')).toBe(false);
  });
});

describe('전화 주문', () => {
  it('books a call with brand, source and tags, and an admin keeps the lists', async () => {
    const { calls } = await mount(<PhoneOrdersScreen />, {
      'GET /v1/admin/services': [{ code: 'sofa', pricing: { type: 'quote' } }],
      'GET /v1/admin/office/lists': LISTS,
      'POST /v1/admin/phone-orders': (c: FakeCall) => ({
        status: 201,
        body: {
          booking: { id: 'b1', number: 'BK2612-00001', ...(c.body as object) },
          customer: { id: 'u1', new: true, guest: true },
        },
      }),
      'POST /v1/admin/office/lists/sources': { id: 6, name: '당근', color: null, active: true },
      'PUT /v1/admin/office/lists/brands/1': { id: 1, active: false },
    });
    await fireEvent.press(screen.getByRole('button', { name: t('phnSubmit') }));
    expect(await screen.findByText(t('phnErrPhone'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/admin/phone-orders')).toHaveLength(0);

    await fireEvent.changeText(screen.getByLabelText(t('phnPhone')), '+82 10-1234-5678');
    await fireEvent.changeText(screen.getByLabelText(t('phnName')), '김지은');
    await fireEvent.press(await screen.findByRole('button', { name: t('svc_sofa') }));
    await fireEvent.changeText(screen.getByLabelText(t('phnRoad')), '서울 강남구 테헤란로 1');
    await fireEvent.press(await screen.findByRole('button', { name: '우집사' }));
    expect(screen.queryByRole('button', { name: '옛 브랜드' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '네이버' }));
    await fireEvent.press(screen.getByRole('checkbox', { name: 'VIP' }));
    expect(screen.queryByRole('checkbox', { name: '끈 태그' })).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('phnNote')), '오후 통화 원함');
    await fireEvent.press(screen.getByRole('button', { name: t('phnSubmit') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/phone-orders')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/phone-orders')[0]?.body).toEqual(
      expect.objectContaining({
        phone: '01012345678',
        name: '김지은',
        service_code: 'sofa',
        road_address: '서울 강남구 테헤란로 1',
        brand_id: 1,
        inflow_source_id: 5,
        tag_ids: [7],
        note: '오후 통화 원함',
      }),
    );
    expect(await screen.findByText(t('phnDoneGuest', { number: 'BK2612-00001' }))).toBeTruthy();
    expect(screen.getByLabelText(t('phnPhone')).props.value).toBe('');

    await fireEvent.press(screen.getAllByRole('button', { name: t('phnSource') }).at(-1)!);
    await fireEvent.changeText(screen.getByLabelText(t('phnListName')), '당근');
    await fireEvent.press(screen.getByRole('button', { name: t('phnListAdd') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/office/lists/sources')[0]?.body).toEqual({ name: '당근' }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('phnBrand') }).at(-1)!);
    await fireEvent(screen.getByRole('switch', { name: '우집사' }), 'valueChange', false);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/office/lists/brands/1')[0]?.body).toEqual({ active: false }));
  });

  it('keeps the lists from consultants', async () => {
    await mount(
      <PhoneOrdersScreen />,
      { 'GET /v1/admin/services': [], 'GET /v1/admin/office/lists': LISTS },
      'staff_consultant',
    );
    expect(await screen.findByRole('button', { name: t('phnSubmit') })).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('phnListsTitle'))).toBeNull();
  });
});

describe('사무실 정보', () => {
  const office: BookingOffice = {
    brand_id: 2,
    inflow_source_id: null,
    channel: 'phone',
    stage: 'received',
    version: 3,
    tag_ids: [8],
    notes: [{ id: 1, body: '오후 통화 원함', staff_name: '상담원', created_at: '2026-12-01T01:00:00Z' }],
  };

  it('stays hidden while the switch is off', async () => {
    const { calls } = await mount(<OfficePanel bookingId="b1" />, {
      'GET /v1/admin/features': { features: { phone_orders: false } },
    });
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/features')).toHaveLength(1));
    expect(screen.queryByText(t('phnOfficeTitle'))).toBeNull();
    expect(sent(calls, 'GET /v1/admin/bookings/b1/office')).toHaveLength(0);
  });

  it('saves brand, source and tags against the version read, keeps switched-off rows on the booking, and adds notes', async () => {
    const { calls } = await mount(<OfficePanel bookingId="b1" />, {
      'GET /v1/admin/features': { features: { phone_orders: true } },
      'GET /v1/admin/bookings/b1/office': office,
      'GET /v1/admin/office/lists': LISTS,
      'PUT /v1/admin/bookings/b1/office': fail(409, 'booking_changed'),
      'POST /v1/admin/bookings/b1/notes': { ...office, notes: [] },
    });
    expect(await screen.findByText('오후 통화 원함')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('phnChannelPhone'))).toBeTruthy();
    // The booking's switched-off brand and tag stay visible so they can be taken off.
    expect(screen.getByRole('button', { name: '옛 브랜드' })).toBeTruthy();
    expect(screen.getByRole('checkbox', { name: '끈 태그', checked: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: 'VIP' }));
    await fireEvent.press(screen.getByRole('button', { name: '네이버' }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/bookings/b1/office')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/bookings/b1/office')[0]?.body).toEqual({
      brand_id: 2,
      inflow_source_id: 5,
      tag_ids: [8, 7],
      version: 3,
    });
    expect(await screen.findByText(t('phnChanged'))).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText(t('phnNoteAdd')), '현관 비밀번호 문자로 받기');
    await fireEvent.press(screen.getByRole('button', { name: t('phnNoteAddButton') }));
    await waitFor(() =>
      expect(sent(calls, 'POST /v1/admin/bookings/b1/notes')[0]?.body).toEqual({ body: '현관 비밀번호 문자로 받기' }),
    );
  });

  it('keeps a half-typed note through a save and takes the stored choices from the new version', async () => {
    let stored = office;
    const { calls } = await mount(<OfficePanel bookingId="b1" />, {
      'GET /v1/admin/features': { features: { phone_orders: true } },
      'GET /v1/admin/bookings/b1/office': () => ({ body: stored }),
      'GET /v1/admin/office/lists': LISTS,
      'PUT /v1/admin/bookings/b1/office': () => {
        stored = { ...office, inflow_source_id: 5, version: 4 };
        return { body: stored };
      },
    });
    expect(await screen.findByText('오후 통화 원함')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('phnNoteAdd')), '반쯤 쓴 메모');
    await fireEvent.press(screen.getByRole('button', { name: '네이버' }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/bookings/b1/office').length).toBeGreaterThan(1));
    await waitFor(() =>
      expect(screen.getByRole('button', { name: t('save') }).props.accessibilityState).toMatchObject({
        disabled: true,
      }),
    );
    expect(screen.getByLabelText(t('phnNoteAdd')).props.value).toBe('반쯤 쓴 메모');
  });
});
