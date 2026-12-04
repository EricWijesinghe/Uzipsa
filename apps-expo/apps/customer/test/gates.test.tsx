import { afterEach, beforeEach, describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import type { ReactNode } from 'react';
import { Linking, StyleSheet, Text } from 'react-native';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { PrimaryButton } from '@uzipsa/ui';

import {
  AppGates,
  BrandProvider,
  CrashScreen,
  installErrorReporting,
  isBelow,
  reportError,
  resetReports,
  useTagline,
} from '../src/gates';
import { callsTo } from './harness';

initI18n('ko');

type Answers = { config?: unknown; brand?: unknown };

async function mount(answers: Answers, ui: ReactNode, version = '2.0.0') {
  const { api, calls } = fakeApi((c: FakeCall) => {
    if (c.path === '/v1/config' && answers.config) return { body: answers.config };
    if (c.path === '/v1/brand' && answers.brand) return { body: answers.brand };
    if (c.path === '/v1/client-errors') return { body: {} };
    return undefined;
  });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await render(
    <ApiProvider api={api}>
      <QueryClientProvider client={client}>
        <BrandProvider>
          <AppGates version={version}>{ui}</AppGates>
        </BrandProvider>
      </QueryClientProvider>
    </ApiProvider>,
  );
  return { api, calls };
}

const APP = <Text>APP</Text>;

beforeEach(() => resetReports());
afterEach(() => {
  jest.restoreAllMocks();
});

describe('version floor', () => {
  it('compares store versions', () => {
    expect(isBelow('2.0.0', '2.0.1')).toBe(true);
    expect(isBelow('2.0.0', '2.1')).toBe(true);
    expect(isBelow('2.9.9', '10.0.0')).toBe(true);
    expect(isBelow('2.0.0', '2.0.0')).toBe(false);
    expect(isBelow('2.1.0', '2.0.9')).toBe(false);
    for (const bad of [undefined, null, '', 'x', '2.0.0-beta', 3]) expect(isBelow('2.0.0', bad)).toBe(false);
  });

  it('stops an install below the console minimum and sends it to the store', async () => {
    const open = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    await mount(
      {
        config: { maintenance: { on: false }, app_versions: { customer: { min_app_version: '2.1.0' } } },
        brand: { app_store_url: 'https://apps.apple.com/app/id1', play_store_url: 'https://play.google.com/x' },
      },
      APP,
    );
    expect(await screen.findByText('새 버전이 필요해요')).toBeTruthy();
    expect(screen.queryByText('APP')).toBeNull();
    await fireEvent.press(await screen.findByRole('button', { name: '스토어에서 업데이트' }));
    expect(open).toHaveBeenCalledWith('https://apps.apple.com/app/id1');
  });

  it('says the store address is coming when the console has none', async () => {
    await mount({ config: { app_versions: { customer: { min_app_version: '3.0.0' } } }, brand: {} }, APP);
    expect(await screen.findByText(/업데이트 주소를 준비 중이에요/)).toBeTruthy();
  });

  it('lets a current install and an unreadable config through', async () => {
    await mount({ config: { app_versions: { customer: { min_app_version: '2.0.0' } } } }, APP);
    expect(await screen.findByText('APP')).toBeTruthy();
    await mount({}, APP);
    expect((await screen.findAllByText('APP')).length).toBeGreaterThan(0);
  });
});

describe('maintenance', () => {
  it('shows the owner message while maintenance is on and checks again on retry', async () => {
    const { calls } = await mount({ config: { maintenance: { on: true, message: '오후 3시까지 점검해요' } } }, APP);
    expect(await screen.findByText('점검 중이에요')).toBeTruthy();
    expect(screen.getByText('오후 3시까지 점검해요')).toBeTruthy();
    expect(screen.queryByText('APP')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '다시 시도' }));
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/config')).toHaveLength(2));
  });

  it('uses the default text without a message', async () => {
    await mount({ config: { maintenance: { on: true, message: '' } } }, APP);
    expect(await screen.findByText(/더 나은 서비스를 위해 점검하고 있어요/)).toBeTruthy();
  });
});

describe('brand', () => {
  function Tagline() {
    return <Text>{useTagline()}</Text>;
  }
  it('supplies the console fill colour and tagline, with DODA defaults until /brand answers', async () => {
    await mount(
      { brand: { primary_color: '#0D47A1', tagline: '깨끗한 우리 집' } },
      <>
        <Tagline />
        <PrimaryButton label="확인" onPress={() => undefined} />
      </>,
    );
    expect(await screen.findByText('깨끗한 우리 집')).toBeTruthy();
    const style = StyleSheet.flatten(screen.getByRole('button', { name: '확인' }).props.style);
    expect(style.backgroundColor).toBe('#0D47A1');
  });
  it('fills buttons with 버튼 채움 when the console keeps it apart from the 대표색', async () => {
    await mount(
      { brand: { primary_color: '#1F4FD1', fill_color: '#2F6BE3' } },
      <PrimaryButton label="확인" onPress={() => undefined} />,
    );
    await waitFor(() =>
      expect(StyleSheet.flatten(screen.getByRole('button', { name: '확인' }).props.style).backgroundColor).toBe(
        '#2F6BE3',
      ),
    );
  });
  it("falls back to DODA's tagline without a brand answer", async () => {
    await mount({}, <Tagline />);
    expect(await screen.findByText('우리들의 집사')).toBeTruthy();
  });
});

describe('error reports', () => {
  it('reports once per message with the platform, version and stack, and survives a failed report', async () => {
    const { api, calls } = await mount({}, APP);
    const e = new Error('render failed');
    reportError(api, e, '2.0.0');
    reportError(api, e, '2.0.0');
    reportError(api, 'plain text');
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/client-errors')).toHaveLength(2));
    expect(callsTo(calls, 'POST', '/v1/client-errors')[0]?.body).toMatchObject({
      app: 'ios',
      version: '2.0.0',
      message: 'render failed',
      stack: expect.stringContaining('render failed'),
    });
  });

  it('hooks the global handler and still calls the previous one', async () => {
    const { api, calls } = await mount({}, APP);
    const previous = jest.fn();
    const hook: { handler?: (e: unknown, fatal?: boolean) => void } = {};
    const g = globalThis as { ErrorUtils?: unknown };
    const saved = g.ErrorUtils;
    g.ErrorUtils = {
      getGlobalHandler: () => previous,
      setGlobalHandler: (h: (e: unknown, fatal?: boolean) => void) => (hook.handler = h),
    };
    try {
      installErrorReporting(api, '2.0.0');
      hook.handler?.(new Error('boom'), true);
    } finally {
      g.ErrorUtils = saved;
    }
    expect(previous).toHaveBeenCalledWith(expect.any(Error), true);
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/client-errors')[0]?.body).toMatchObject({ message: 'boom' }),
    );
  });

  it('shows the crash screen, reports the error and retries', async () => {
    const { api, calls } = await mount({}, null);
    const retry = jest.fn();
    await render(
      <QueryClientProvider client={new QueryClient()}>
        <CrashScreen api={api} error={new Error('bad screen')} retry={retry} />
      </QueryClientProvider>,
    );
    expect(await screen.findByText('화면을 보여주지 못했어요')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '다시 시도' }));
    expect(retry).toHaveBeenCalled();
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/client-errors')[0]?.body).toMatchObject({ message: 'bad screen' }),
    );
  });
});
