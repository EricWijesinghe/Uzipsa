import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiProvider, memoryKeyStore } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import TabsLayout from '../app/(tabs)/_layout';
import Chat from '../app/(tabs)/chat';
import Me from '../app/(tabs)/me';
import Notices from '../app/(tabs)/notices';
import Stats from '../app/(tabs)/stats';
import { isMine, percent, statsRange } from '../src/comms';
import { GlassPrefProvider, setAppStore } from '../src/store';

initI18n('ko');
jest.setTimeout(30_000);

type Answer = { status?: number; body?: unknown } | undefined;
const route = (c: FakeCall) => `${c.method} ${c.path}`;

async function setup(server: (c: FakeCall) => Answer, initialUrl: string, role: 'pro' | 'member') {
  setAppStore(memoryKeyStore());
  const { api, calls } = fakeApi(server, 'team');
  await api.session.save({ access_token: 'a1', refresh_token: 'r1', role, subject: 's1' });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <GlassPrefProvider>
          <ToastProvider>
            <Stack screenOptions={{ headerShown: false }} />
          </ToastProvider>
        </GlassPrefProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
  await renderRouter(
    {
      _layout: Layout,
      '(tabs)/_layout': TabsLayout,
      '(tabs)/stats': Stats,
      '(tabs)/chat': Chat,
      '(tabs)/notices': Notices,
      '(tabs)/me': Me,
    },
    { initialUrl },
  );
  return { calls };
}

const caps = (actor: string) => ({ body: { actor, capabilities: {} } });

// Only the date is fixed; timers stay real so the screen's queries and waitFor run as usual.
const REAL_TIMERS = [
  'setTimeout',
  'clearTimeout',
  'setInterval',
  'clearInterval',
  'setImmediate',
  'clearImmediate',
  'nextTick',
  'queueMicrotask',
  'requestAnimationFrame',
  'cancelAnimationFrame',
  'requestIdleCallback',
  'cancelIdleCallback',
  'hrtime',
  'performance',
] as const;

describe('comms helpers', () => {
  // 2030-01-10 23:30 KST = 14:30 UTC.
  const NOW = Date.UTC(2030, 0, 10, 14, 30);
  it('gives the last seven days or this month so far, in Korean dates', () => {
    expect(statsRange('week', NOW)).toEqual(['2030-01-04', '2030-01-10']);
    expect(statsRange('month', NOW)).toEqual(['2030-01-01', '2030-01-10']);
    expect(statsRange('month', Date.UTC(2030, 0, 31, 15, 30))).toEqual(['2030-02-01', '2030-02-01']);
  });
  it('puts only the crew member’s own lines on their side', () => {
    expect(isMine({ sender: 'crew' })).toBe(true);
    expect(isMine({ sender: 'staff' })).toBe(false);
    expect(isMine({ sender: 'system' })).toBe(false);
    expect(percent(0.667)).toBe(67);
  });
});

describe('통계', () => {
  it('shows a leader their revenue, jobs, rating and on-time arrivals', async () => {
    // Mid-month: on the 7th the 7-day and month ranges are the same days and nothing is fetched again.
    jest.useFakeTimers({ now: Date.UTC(2030, 0, 15, 3), doNotFake: [...REAL_TIMERS] });
    const { calls } = await setup(
      (c) => {
        if (route(c) === 'GET /v1/me/capabilities') return caps('team_leader');
        if (route(c) === 'GET /v1/team/stats')
          return {
            body: {
              from: '2030-01-04',
              to: '2030-01-10',
              jobs_assigned: 4,
              jobs_done: 3,
              jobs_cancelled: 1,
              revenue: 380000,
              rating_avg: 4.5,
              rating_count: 2,
              checked_in: 2,
              on_time: 1,
              on_time_rate: 0.5,
            },
          };
        return undefined;
      },
      '/stats',
      'pro',
    );
    expect(await screen.findByText('완료 3 / 배정 4')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('취소 1건')).toBeTruthy();
    expect(screen.getByText('4.5점 (2건)')).toBeTruthy();
    expect(screen.getByText('50% (1/2)')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '이번 달' }));
    await waitFor(() => expect(calls.filter((c) => c.path === '/v1/team/stats').length).toBe(2));
    expect(calls.some((c) => c.path === '/v1/team/worker/stats')).toBe(false);
    jest.useRealTimers();
  });

  it('shows a worker their days and pay, and the days still without a wage', async () => {
    await setup(
      (c) => {
        if (route(c) === 'GET /v1/me/capabilities') return caps('worker');
        if (route(c) === 'GET /v1/team/worker/stats')
          return {
            body: {
              from: 'x',
              to: 'y',
              days_offered: 4,
              days_accepted: 2,
              days_rejected: 1,
              days_pending: 1,
              days_worked: 2,
              pay: 120000,
              days_wage_unset: 1,
            },
          };
        return undefined;
      },
      '/stats',
      'member',
    );
    expect(await screen.findByText('2일')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('일당이 아직 정해지지 않은 날이 1일 있어요')).toBeTruthy();
    expect(screen.getByText('1일')).toBeTruthy();
  });
});

describe('채팅', () => {
  it('shows the office’s replies and sends a trimmed message', async () => {
    let sent = false;
    const { calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'GET /v1/me/capabilities':
            return caps('team_leader');
          case 'GET /v1/team/chat':
            return { body: { id: 'T1', topic: 'crew', last_message_at: 'x', unread_member: 1 } };
          case 'GET /v1/team/chat/messages':
            return {
              body: [
                {
                  id: 'm1',
                  thread_id: 'T1',
                  sender: 'staff',
                  kind: 'text',
                  body: { text: '내일 7시 집합이에요' },
                  created_at: 'x',
                },
                ...(sent
                  ? [
                      {
                        id: 'm2',
                        thread_id: 'T1',
                        sender: 'crew',
                        kind: 'text',
                        body: { text: '알겠습니다' },
                        created_at: 'y',
                      },
                    ]
                  : []),
              ],
            };
          case 'POST /v1/team/chat/messages':
            sent = true;
            return {
              body: {
                id: 'm2',
                thread_id: 'T1',
                sender: 'crew',
                kind: 'text',
                body: { text: '알겠습니다' },
                created_at: 'y',
              },
            };
          case 'POST /v1/team/chat/read':
            return { body: { ok: true } };
          default:
            return undefined;
        }
      },
      '/chat',
      'pro',
    );
    expect(await screen.findByText('내일 7시 집합이에요')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('사무실')).toBeTruthy();
    await waitFor(() => expect(calls.some((c) => route(c) === 'POST /v1/team/chat/read')).toBe(true));
    await fireEvent.changeText(screen.getByLabelText('메시지'), '  알겠습니다 ');
    await fireEvent.press(screen.getByRole('button', { name: '보내기' }));
    await waitFor(() =>
      expect(calls.find((c) => route(c) === 'POST /v1/team/chat/messages')?.body).toEqual({
        kind: 'text',
        text: '알겠습니다',
      }),
    );
    expect(await screen.findByText('알겠습니다')).toBeTruthy();
  });
});

describe('채팅 배지', () => {
  it('counts unread office replies on the 채팅 tab and leaves them unread while the chat is not open', async () => {
    const { calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'GET /v1/me/capabilities':
            return caps('worker');
          case 'GET /v1/team/chat':
            return { body: { id: 'T1', topic: 'crew', last_message_at: 'x', unread_member: 2 } };
          case 'GET /v1/team/notices':
            return { body: [] };
          default:
            return undefined;
        }
      },
      '/notices',
      'member',
    );
    expect(await screen.findByText('2')).toBeTruthy();
    expectAccessiblePressables();
    expect(calls.some((c) => route(c) === 'POST /v1/team/chat/read')).toBe(false);
  });
});

describe('공지', () => {
  it('lists the office notices with the pinned one marked, or says there are none', async () => {
    await setup(
      (c) => {
        if (route(c) === 'GET /v1/me/capabilities') return caps('worker');
        if (route(c) === 'GET /v1/team/notices')
          return {
            body: [
              {
                id: 1,
                audience: 'workers',
                title: '안전 수칙',
                body: '장갑 착용',
                pinned: true,
                created_at: '2030-01-09T00:00:00Z',
              },
            ],
          };
        return undefined;
      },
      '/notices',
      'member',
    );
    expect(await screen.findByText('안전 수칙')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('고정')).toBeTruthy();
    expect(screen.getByText('장갑 착용')).toBeTruthy();
  });

  it('says so when there is no notice', async () => {
    await setup(
      (c) => {
        if (route(c) === 'GET /v1/me/capabilities') return caps('team_leader');
        if (route(c) === 'GET /v1/team/notices') return { body: [] };
        return undefined;
      },
      '/notices',
      'pro',
    );
    expect(await screen.findByText('공지가 없어요')).toBeTruthy();
    expectAccessiblePressables();
  });
});
