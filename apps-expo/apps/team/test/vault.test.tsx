import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen } from '@testing-library/react-native';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n, i18next } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { REVEAL_SECONDS, TeamVaultCard } from '../src/vault';

initI18n('ko');
jest.setTimeout(30_000);

const gate = {
  id: 'v1',
  kind: 'login',
  title: '현장 출입문',
  url: null,
  username: 'door',
  file_name: null,
  updated_at: 'x',
};

async function mount(server: (c: FakeCall) => { status?: number; body?: unknown } | undefined) {
  const { api, calls } = fakeApi(server, 'team');
  await api.session.save({ access_token: 'a1', refresh_token: 'r1', role: 'pro', subject: 's1' });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await render(
    <ApiProvider api={api}>
      <QueryClientProvider client={client}>
        <ToastProvider>
          <TeamVaultCard />
        </ToastProvider>
      </QueryClientProvider>
    </ApiProvider>,
  );
  return calls;
}

describe('공용 계정', () => {
  it('lists the shared logins and shows a password for a while', async () => {
    jest.useFakeTimers();
    try {
      const calls = await mount((c) =>
        c.path === '/v1/team/vault/items'
          ? { body: { items: [gate] } }
          : c.path === '/v1/team/vault/items/v1/reveal'
            ? { body: { secret: '4321*' } }
            : undefined,
      );
      expect(await screen.findByText('현장 출입문')).toBeTruthy();
      expectAccessiblePressables();
      await fireEvent.press(screen.getByRole('button', { name: i18next.t('vltShow') }));
      expect(await screen.findByText('4321*')).toBeTruthy();
      expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
      // One tick a second, each scheduled after the last render.
      for (let i = 0; i <= REVEAL_SECONDS; i++) {
        await act(async () => {
          jest.advanceTimersByTime(1000);
        });
      }
      expect(screen.queryByText('4321*')).toBeNull();
    } finally {
      jest.useRealTimers();
    }
  });

  it('stays away while the vault is off', async () => {
    await mount(() => ({ status: 404, body: { error: { code: 'not_found' } } }));
    await act(async () => {
      await Promise.resolve();
    });
    expect(screen.queryByText(i18next.t('vltTeamTitle'))).toBeNull();
  });
});
