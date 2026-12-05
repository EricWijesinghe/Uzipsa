import { describe, expect, it, jest, beforeEach } from '@jest/globals';
import { fireEvent, screen } from '@testing-library/react-native';
import { router } from 'expo-router';

import type { DashboardHome, HomePeriod } from '@uzipsa/api';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';
import { GlassProvider } from '@uzipsa/ui/src/glass';

import { groupsFor, LANDING } from '../src/nav';
import HomeScreen from '../src/screens/home';
import { change, conversion, tiles } from '../src/screens/home-figures';
import { linkedFilters, NO_FILTERS } from '../src/screens/schedule';
import { mount, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => {
  const { Text: MockText } = jest.requireActual<typeof import('react-native')>('react-native');
  return {
    useLocalSearchParams: () => ({}),
    router: { push: jest.fn(), replace: jest.fn() },
    Redirect: ({ href }: { href: string }) => <MockText>{`redirect ${href}`}</MockText>,
  };
});

const period = (p: Partial<HomePeriod> = {}): HomePeriod => ({
  from: '2026-12-05',
  to: '2026-12-05',
  consults: 0,
  converted: 0,
  paid: 0,
  coupons: 0,
  customers: 0,
  revenue: null,
  refunds: null,
  ...p,
});

function home(money: boolean, extra: Partial<DashboardHome> = {}): DashboardHome {
  const m = (n: number) => (money ? n : null);
  return {
    today: '2026-12-05',
    periods: {
      today: period({ consults: 4, converted: 1, paid: 2, revenue: m(300_000), refunds: m(0) }),
      yesterday: period({ consults: 2, paid: 2, revenue: m(200_000), refunds: m(0) }),
      week: period({ consults: 10, paid: 5, revenue: m(900_000), refunds: m(50_000) }),
      prev_week: period({ consults: 10, paid: 4, revenue: m(800_000), refunds: m(0) }),
      month: period({ consults: 30, paid: 12, revenue: m(2_000_000), refunds: m(50_000) }),
      prev_month: period({ consults: 20, paid: 10, revenue: m(1_500_000), refunds: m(0) }),
    },
    daily: Array.from({ length: 14 }, (_, i) => ({
      date: `2026-11-${String(22 + i).padStart(2, '0')}`,
      consults: i,
      paid: 1,
      revenue: m(1000),
    })),
    queue: {
      requested: 3,
      requested_due_soon: 1,
      refund_requests: 2,
      refund_request_booking: 'bk-refund',
      dead_letters: 1,
    },
    upcoming: [
      {
        id: 'b1',
        number: 'BK-1',
        visit_date: '2026-12-05',
        start_hour: 9,
        service_code: 'studio',
        status: 1,
        team_name: null,
      },
      {
        id: 'b2',
        number: 'BK-2',
        visit_date: '2026-12-06',
        start_hour: 14,
        service_code: 'studio',
        status: 1,
        team_name: '반짝팀',
      },
      {
        id: 'b3',
        number: 'BK-3',
        visit_date: '2026-12-09',
        start_hour: 10,
        service_code: 'studio',
        status: 1,
        team_name: null,
      },
    ],
    reviews: [
      { booking_id: 'b9', rating: 4, body: '깨끗해요', service_code: 'studio', created_at: '2026-12-04T01:00:00Z' },
    ],
    review_count: 7,
    health: money
      ? {
          toss: 'live',
          sms_configured: true,
          sms_last_ok_at: '2026-12-05T00:00:00Z',
          sms_last_fail_at: null,
          sms_balance: 12_000,
          sms_checked_at: null,
          backup_at: '2026-12-05T18:00:00Z',
          backup_ok: true,
          version: '3.11.1',
        }
      : null,
    ...extra,
  };
}

const routes = (h: DashboardHome, consoleHome = 'dashboard') => ({
  'GET /v1/admin/dashboard': {
    unread_threads: 5,
    unassigned: 2,
    average_rating: 4.6,
    console_home: consoleHome,
    home: h,
  },
  'GET /v1/admin/features': { features: { team_app: false, phone_orders: true } },
});

beforeEach(() => {
  jest.mocked(router.push).mockClear();
});

describe('home figures', () => {
  it('compares with the period before in whole percent', () => {
    expect(change(3, 2)).toEqual({ kind: 'up', pct: 50 });
    expect(change(1, 4)).toEqual({ kind: 'down', pct: 75 });
    expect(change(2, 2)).toEqual({ kind: 'same', pct: 0 });
    expect(change(5, 0)).toEqual({ kind: 'new', pct: 0 });
    expect(conversion(period({ consults: 4, converted: 1 }))).toBe(25);
    expect(conversion(period())).toBeNull();
  });

  it('leaves the money tiles out when the server sent no money', () => {
    const won = (n: number) => `${n}원`;
    const staff = tiles(period({ consults: 1 }), period(), t, won).map((x) => x.label);
    expect(staff).not.toContain('hmKRevenue');
    expect(staff).not.toContain('hmKAvg');
    const admin = tiles(period({ revenue: 10, paid: 2 }), period({ revenue: 0 }), t, won);
    expect(admin.find((x) => x.label === 'hmKAvg')?.cur).toBe(5);
  });

  it('opens the schedule filtered by a linked stage or day', () => {
    expect(linkedFilters('requested').stage).toBe('requested');
    expect(linkedFilters(undefined, '2026-12-06')).toEqual({ ...NO_FILTERS, day: '2026-12-06', stage: 'paid' });
    expect(linkedFilters('nope', 'bad')).toEqual(NO_FILTERS);
  });
});

describe('홈 in the menu', () => {
  it('is the first row and where signing in lands, unless 운영 규칙 says 상담함', () => {
    expect(LANDING).toBe('home');
    expect(groupsFor('staff_consultant')[0]?.sections[0]?.slug).toBe('home');
    expect(groupsFor('staff_admin', undefined, false, 'inbox')[0]?.sections.map((x) => x.slug)).toEqual([
      'inbox',
      'schedule',
      'pricing',
      'banners',
    ]);
  });
});

describe('홈', () => {
  it('shows a consultant the work and the counts, without money or the system strip', async () => {
    const { calls } = await mount(<HomeScreen />, routes(home(false)), 'staff_consultant');
    expect(await screen.findByText(t('hmQReplies'))).toBeTruthy();
    expect(calls.some((c) => c.path === '/v1/admin/dashboard' && c.query === '?view=home')).toBe(true);
    expect(screen.getByText(t('hmQDueSoon', { n: 1 }))).toBeTruthy();
    expect(screen.queryByText(t('hmQRefunds'))).toBeNull();
    expect(screen.queryByText(t('hmKRevenue'))).toBeNull();
    expect(screen.queryByText(t('hmToss'))).toBeNull();
    expect(screen.queryByText(t('hmABanner'))).toBeNull();
    expect(screen.getByText(t('hmAPhone'))).toBeTruthy();
    expect(screen.getByText(t('hmAvgRating', { rating: '4.6', count: 7 }))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('link', { name: `${t('hmQRequested')}, ${t('hmCount', { n: 3 })}` }));
    expect(router.push).toHaveBeenCalledWith('/schedule?stage=requested');
  });

  it('shows an admin money, the change against the period before and the system strip', async () => {
    await mount(<HomeScreen />, routes(home(true)));
    expect(await screen.findByText(t('hmKRevenue'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('link', { name: `${t('hmQRefunds')}, ${t('hmCount', { n: 2 })}` }));
    expect(router.push).toHaveBeenCalledWith('/schedule?booking=bk-refund');
    expect(screen.getByText(t('hmTossLive'))).toBeTruthy();
    expect(screen.getAllByText(t('hmUp', { pct: 50 })).length).toBeGreaterThan(0);
    await fireEvent.press(screen.getByText(t('hmMonth')));
    expect(screen.getByText(t('hmVsMonth'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('says so when nothing waits, no visits are coming and there are no reviews', async () => {
    const quiet = home(false, {
      queue: { requested: 0, requested_due_soon: 0, refund_requests: 0, refund_request_booking: null, dead_letters: 0 },
      upcoming: [],
      reviews: [],
      review_count: 0,
    });
    await mount(<HomeScreen />, {
      ...routes(quiet),
      'GET /v1/admin/dashboard': { unread_threads: 0, console_home: 'dashboard', home: quiet },
    });
    expect(await screen.findByText(t('hmQEmpty'))).toBeTruthy();
    expect(screen.getByText(t('hmNoVisits'))).toBeTruthy();
    expect(screen.getByText(t('hmNoReviews'))).toBeTruthy();
  });

  it('draws the strip, the actions and the period tabs in liquid glass while the console shows glass', async () => {
    await mount(
      <GlassProvider>
        <HomeScreen />
      </GlassProvider>,
      routes(home(true)),
    );
    expect(await screen.findByText(t('hmTossLive'))).toBeTruthy();
    const shadows = JSON.stringify(screen.toJSON());
    // The first action is the page's primary capsule and glows the fill; the status dots glow their colour.
    expect(shadows).toContain('0 10px 24px -8px rgba(47,107,227,0.55)');
    expect(shadows).toContain('0 0 8px 1px rgba(47,107,227,0.55)');
    // The periods are glass tabs, not chips.
    await fireEvent.press(screen.getByRole('tab', { name: t('hmMonth') }));
    expect(screen.getByText(t('hmVsMonth'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('link', { name: t('hmACoupon') }));
    expect(router.push).toHaveBeenCalledWith('/marketing');
    expectAccessiblePressables();
  });

  it('goes on to 상담함 when the owner set the console to open there', async () => {
    await mount(<HomeScreen />, routes(home(false), 'inbox'));
    expect(await screen.findByText('redirect /inbox')).toBeTruthy();
  });
});
