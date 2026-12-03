import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { Text } from 'react-native';

import { ApiProvider, memoryKeyStore } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n, i18next } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import TabsLayout from '../app/(tabs)/_layout';
import More from '../app/(tabs)/more';
import Vault from '../app/(tabs)/vault';
import { GlassPrefProvider, setAppStore } from '../src/store';
import { MAX_TABS, moreRows, TAB_ROUTES, teamTabs } from '../src/tabs';

initI18n('ko');
jest.setTimeout(30_000);

const t = (k: string) => i18next.t(k);
type Answer = { status?: number; body?: unknown } | undefined;

describe('tab rules', () => {
  it('keeps the bar at five or fewer, 작업 for leaders only', () => {
    expect(teamTabs('team_leader')).toEqual(['jobs', 'crew', 'chat', 'more', 'me']);
    expect(teamTabs('worker')).toEqual(['crew', 'chat', 'more', 'me']);
    expect(teamTabs(undefined)).toEqual(teamTabs('worker'));
    for (const actor of ['team_leader', 'worker', undefined]) {
      const bar = teamTabs(actor);
      expect(bar.length).toBeLessThanOrEqual(MAX_TABS);
      // Every page is reachable once: in the bar or under 더보기.
      const reach = [...bar, ...moreRows(actor, true)];
      expect(new Set(reach).size).toBe(reach.length);
    }
    expect([...teamTabs('team_leader'), ...moreRows('team_leader', true)].sort()).toEqual([...TAB_ROUTES].sort());
  });

  it('lists 정산 for leaders only and 공용 계정 only when the vault answered for an allowed role', () => {
    expect(moreRows('team_leader', false)).toEqual(['settle', 'stats', 'notices']);
    expect(moreRows('team_leader', true)).toEqual(['settle', 'stats', 'notices', 'vault']);
    expect(moreRows('worker', true)).toEqual(['stats', 'notices', 'vault']);
    expect(moreRows('worker', false)).toEqual(['stats', 'notices']);
    expect(moreRows('office', true)).toEqual(['stats', 'notices']);
    expect(moreRows(undefined, true)).toEqual(['stats', 'notices']);
  });
});

const gate = {
  id: 'v1',
  kind: 'login',
  title: '현장 출입문',
  url: null,
  username: 'door',
  file_name: null,
  updated_at: 'x',
};

/** actor: the role /v1/me/capabilities answers; vault: what /v1/team/vault/items answers. */
function server(actor: string, vault: Answer) {
  return (c: FakeCall): Answer => {
    if (c.path === '/v1/me/capabilities') return { body: { actor, capabilities: {} } };
    if (c.path === '/v1/team/chat') return { body: { messages: [], unread_member: 0 } };
    if (c.path === '/v1/team/vault/items') return vault;
    return undefined;
  };
}

const stub = (name: string) =>
  function Stub() {
    return <Text>{`page:${name}`}</Text>;
  };

async function setup(answer: (c: FakeCall) => Answer, role: string, initialUrl = '/more') {
  const { api, calls } = fakeApi(answer, 'team');
  await api.session.save({ access_token: 'a1', refresh_token: 'r1', role, subject: 's1' });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={client}>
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
      '(tabs)/more': More,
      '(tabs)/vault': Vault,
      ...Object.fromEntries(
        ['jobs', 'crew', 'chat', 'me', 'settle', 'stats', 'notices'].map((n) => [`(tabs)/${n}`, stub(n)]),
      ),
    },
    { initialUrl },
  );
  return calls;
}

const buttons = (key: string) => screen.queryAllByRole('button', { name: t(key) }).length;
const OFF: Answer = { status: 404, body: { error: { code: 'not_found' } } };

beforeEach(() => setAppStore(memoryKeyStore()));

describe('tab bar', () => {
  it('shows a leader 작업, 근무, 채팅, 더보기 and 내 정보; 정산, 통계 and 공지 only as 더보기 rows', async () => {
    await setup(server('team_leader', OFF), 'pro');
    expect(await screen.findByRole('button', { name: t('tmTabJobs') })).toBeTruthy();
    expectAccessiblePressables();
    for (const key of ['crTab', 'tmTabChat', 'tabMore', 'tmTabMe']) expect(buttons(key)).toBe(1);
    for (const key of ['tmTabSettle', 'tmTabStats', 'tmTabNotices']) expect(buttons(key)).toBe(1);
  });

  it('shows a worker 근무, 채팅, 더보기 and 내 정보, with no 작업 and no 정산 anywhere', async () => {
    const calls = await setup(server('worker', OFF), 'member');
    await waitFor(() => expect(calls.some((c) => c.path === '/v1/team/vault/items')).toBe(true));
    for (const key of ['crTab', 'tmTabChat', 'tabMore', 'tmTabMe', 'tmTabStats', 'tmTabNotices']) {
      expect(buttons(key)).toBe(1);
    }
    expect(buttons('tmTabJobs')).toBe(0);
    expect(buttons('tmTabSettle')).toBe(0);
  });

  it('sends a worker who opens 정산 by address back to the first tab', async () => {
    await setup(server('worker', OFF), 'member', '/settle');
    expect(await screen.findByText('page:crew')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText('page:settle')).toBeNull();
  });
});

describe('더보기', () => {
  it('opens a page from its row', async () => {
    await setup(server('team_leader', OFF), 'pro');
    await fireEvent.press(await screen.findByRole('button', { name: t('tmTabSettle') }));
    expect(await screen.findByText('page:settle')).toBeTruthy();
    expectAccessiblePressables();
  });

  it('hides 공용 계정 while the vault is off', async () => {
    const calls = await setup(server('worker', OFF), 'member');
    await waitFor(() => expect(calls.some((c) => c.path === '/v1/team/vault/items')).toBe(true));
    await act(async () => {
      await Promise.resolve();
    });
    expect(screen.queryByRole('button', { name: t('vltTeamTitle') })).toBeNull();
  });

  it('hides 공용 계정 from a role the vault refuses', async () => {
    const calls = await setup(server('worker', { status: 403, body: { error: { code: 'forbidden' } } }), 'member');
    await waitFor(() => expect(calls.some((c) => c.path === '/v1/team/vault/items')).toBe(true));
    await act(async () => {
      await Promise.resolve();
    });
    expect(screen.queryByRole('button', { name: t('vltTeamTitle') })).toBeNull();
  });

  it('never asks the vault for a role outside its policy', async () => {
    const calls = await setup(server('office', { body: { items: [gate] } }), 'member');
    await waitFor(() => expect(calls.some((c) => c.path === '/v1/me/capabilities')).toBe(true));
    expect(await screen.findByRole('button', { name: t('tmTabStats') })).toBeTruthy();
    expectAccessiblePressables();
    await act(async () => {
      await Promise.resolve();
    });
    expect(calls.some((c) => c.path === '/v1/team/vault/items')).toBe(false);
    expect(screen.queryByRole('button', { name: t('vltTeamTitle') })).toBeNull();
  });

  it('opens 공용 계정 once the vault is on for an allowed role', async () => {
    await setup(server('worker', { body: { items: [gate] } }), 'member');
    await fireEvent.press(await screen.findByRole('button', { name: t('vltTeamTitle') }));
    expect(await screen.findByText('현장 출입문')).toBeTruthy();
    expectAccessiblePressables();
  });

  it('says so when the vault is on but nothing is shared', async () => {
    await setup(server('team_leader', { body: { items: [] } }), 'pro');
    await fireEvent.press(await screen.findByRole('button', { name: t('vltTeamTitle') }));
    expect(await screen.findByText(t('vltEmpty'))).toBeTruthy();
    expectAccessiblePressables();
  });
});
