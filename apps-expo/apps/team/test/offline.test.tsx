import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiError, ApiProvider, memoryKeyStore } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import type { OfflineState } from '@uzipsa/offline';
import { memorySql } from '@uzipsa/offline/test/node-sql';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import JobDetail from '../app/job/[id]';
import { OfflineProvider, orStored, type OfflineDeps } from '../src/offline';
import { bannerLine, nextStep, opStep, shownProgress } from '../src/progress';
import { GlassPrefProvider, setAppStore } from '../src/store';

initI18n('ko');
jest.setTimeout(30_000);

const job = (over: Record<string, unknown> = {}) => ({
  id: 'j1',
  number: 'BK2601-00001',
  service_code: 'kitchen',
  visit_date: '2030-01-10',
  start_hour: 9,
  minutes: 120,
  status: 2,
  balance_paid: false,
  entry_code_set: false,
  customer_open: true,
  customer_name: '김지은',
  customer_phone: '01012345678',
  address: null,
  visit_notes: null,
  progress: null,
  version: 3,
  team_memo: null,
  ...over,
});

const state = (over: Partial<OfflineState> = {}): OfflineState => ({
  queued: 0,
  photos: 0,
  blocked: false,
  online: true,
  conflicts: 0,
  ...over,
});

const path = (step: string) => ({ path: `/v1/team/jobs/j1/${step}` });

describe('progress helpers', () => {
  it('offer arrive, then start, and count queued steps as pending', () => {
    expect(opStep(path('arrive'))).toBe('arrived');
    expect(opStep(path('notes'))).toBeNull();
    expect(nextStep({ status: 2, progress: null }, [])).toBe('arrive');
    expect(nextStep({ status: 2, progress: null }, [path('arrive')])).toBe('start');
    expect(nextStep({ status: 2, progress: 'started' }, [])).toBeNull();
    expect(nextStep({ status: 3, progress: null }, [])).toBeNull();
    expect(shownProgress({ progress: 'arrived' }, [path('arrive'), path('notes')])).toEqual({
      step: 'arrived',
      pending: false,
    });
    expect(shownProgress({ progress: 'arrived' }, [path('start')])).toEqual({ step: 'started', pending: true });
  });

  it('show the banner offline or while work waits', () => {
    expect(bannerLine(state())).toBeNull();
    expect(bannerLine(state({ online: false, queued: 2, photos: 1 }))).toEqual({ key: 'tmOffline', count: 3 });
    expect(bannerLine(state({ queued: 1 }))).toEqual({ key: 'tmQueued', count: 1 });
  });

  it('fall back to the stored copy only when there is no answer at all', async () => {
    const stored = async () => 'copy';
    expect(await orStored(async () => 'live', stored)).toBe('live');
    expect(await orStored(() => Promise.reject(new ApiError(0, 'network')), stored)).toBe('copy');
    await expect(orStored(() => Promise.reject(new ApiError(404, 'not_found')), stored)).rejects.toThrow('404');
    await expect(
      orStored(
        () => Promise.reject(new ApiError(0, 'network')),
        async () => null,
      ),
    ).rejects.toThrow('0');
  });
});

async function setup(server: (c: FakeCall) => { status?: number; body?: unknown } | undefined) {
  const { api, calls } = fakeApi(server, 'team');
  await api.session.save({ access_token: 'a1', refresh_token: 'r1', role: 'pro', subject: 's1' });
  const sql = await memorySql();
  const deps: OfflineDeps = {
    open: async () => sql,
    files: { keep: async (u) => u, discard: async () => undefined },
    live: () => null,
  };
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <GlassPrefProvider>
          <ToastProvider>
            <OfflineProvider deps={deps}>
              <Stack screenOptions={{ headerShown: false }} />
            </OfflineProvider>
          </ToastProvider>
        </GlassPrefProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
  await renderRouter({ _layout: Layout, 'job/[id]': JobDetail }, { initialUrl: '/job/j1' });
  return { api, calls, sql };
}

beforeEach(() => setAppStore(memoryKeyStore()));

describe('job detail with the outbox', () => {
  it('sends the arrival with its op id as the Idempotency-Key, then offers the start', async () => {
    let current = job();
    const { calls } = await setup((c) => {
      if (c.method === 'GET' && c.path === '/v1/team/jobs/j1') return { body: current };
      if (c.method === 'GET' && c.path === '/v1/team/sync')
        return { body: { reset: false, cursor: 1, more: false, events: [], jobs: [current], removed: [] } };
      if (c.method === 'POST' && c.path === '/v1/team/jobs/j1/arrive') {
        current = job({ progress: 'arrived' });
        return { body: { progress: 'arrived', seq: 1 } };
      }
      return undefined;
    });
    await fireEvent.press(await screen.findByRole('button', { name: '도착했어요' }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith('/arrive'))).toBe(true));
    const sent = calls.find((c) => c.path.endsWith('/arrive'));
    const body = sent?.body as { client_op_id: string; at: string };
    expect(sent?.headers.get('Idempotency-Key')).toBe(body.client_op_id);
    expect(typeof body.at).toBe('string');
    expect(await screen.findByRole('button', { name: '작업 시작' })).toBeTruthy();
    expectAccessiblePressables();
    // The detail's pill and its progress card both name the step.
    expect(screen.getAllByText('도착').length).toBeGreaterThan(0);
  });

  it('queues a memo on the version the leader saw', async () => {
    const { calls } = await setup((c) => {
      if (c.method === 'GET' && c.path === '/v1/team/jobs/j1') return { body: job({ progress: 'started' }) };
      if (c.method === 'POST' && c.path === '/v1/team/jobs/j1/notes') return { body: { version: 3, seq: 2 } };
      return undefined;
    });
    const field = await screen.findByLabelText('팀 메모', {}, { timeout: 5000 });
    await fireEvent.changeText(field, '주차는 지하 2층');
    await fireEvent.press(screen.getByRole('button', { name: '메모 저장' }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith('/notes'))).toBe(true));
    expect(calls.find((c) => c.path.endsWith('/notes'))?.body).toMatchObject({
      memo: '주차는 지하 2층',
      base_version: 3,
    });
    expect(screen.queryByRole('button', { name: '작업 시작' })).toBeNull();
  });
  it('keeps the step queued without signal and shows the offline banner and the stored job', async () => {
    let online = true;
    const { sql } = await setup((c) => {
      if (!online) return { status: 503, body: { error: { code: 'unavailable' } } };
      if (c.method === 'GET' && c.path === '/v1/team/jobs/j1') return { body: job() };
      if (c.method === 'GET' && c.path === '/v1/team/sync')
        return { body: { reset: false, cursor: 1, more: false, events: [], jobs: [job()], removed: [] } };
      return undefined;
    });
    await screen.findByRole('button', { name: '도착했어요' });
    expectAccessiblePressables();
    online = false;
    await fireEvent.press(screen.getByRole('button', { name: '도착했어요' }));
    await waitFor(async () => {
      const rows = await sql.all<{ path: string }>('SELECT path FROM outbox');
      expect(rows.map((r) => r.path)).toEqual(['/v1/team/jobs/j1/arrive']);
    });
    expect(await screen.findByText('오프라인 – 1건 대기')).toBeTruthy();
  });
});
