import { json, serverResponses } from '@desk/api/testing';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { GIVE_UP_MS } from './keyphone-store';
import { readPcSeat, storePcSeat } from './pc-seat';
import { turns } from './test-keyphone';

import type { TestApp } from '../test-app';

const ME = '/v1/desk/me';
// 김상담에게 배정된 번호(견본의 내 정보)와, 이 PC 가 기억하고 있는 다른 자리.
const SEAT2 = { label: '자리 2', number070: '07012340002' };
const SEAT3 = { label: '자리 3', number070: '07012340003' };
const STORAGE_KEY = 'counselor.keyphone.pc-seat';

async function pass(ms = 0): Promise<void> {
  await act(async () => {
    await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
  });
}

// 김상담이 로그인해 있는 앱.
async function renderApp(path = '/', prepare?: (app: TestApp) => void): Promise<TestApp> {
  const app = createTestApp({ path });
  prepare?.(app);
  render(app.element);
  await act(async () => {
    await app.auth.start();
  });
  await pass();
  return app;
}

function setting(title: string): HTMLElement {
  const row = screen.getByText(title).closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error(`설정에 "${title}" 줄이 없다`);
  }
  return row;
}

describe('이 PC 의 키폰과 배정된 번호', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('기억해 두기', () => {
    it('처음 쓰는 PC 에서는 로그인한 사람의 배정 번호를 이 PC 의 키폰으로 기억한다. 경고는 없다', async () => {
      expect(readPcSeat()).toBeNull();

      await renderApp();

      expect(readPcSeat()).toStrictEqual(SEAT2);
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('같은 번호의 사람이 로그인하면 경고가 없다. 키폰의 표시 이름이 바뀌었으면 새 이름으로 적어 둔다', async () => {
      storePcSeat({ label: '창가 자리', number070: SEAT2.number070 });

      await renderApp();

      expect(readPcSeat()).toStrictEqual(SEAT2);
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('배정된 키폰이 없는 사람이 로그인하면 아무것도 기억하지 않는다', async () => {
      await renderApp('/', (app) => {
        app.server.on('GET', ME, () =>
          json(200, { success: true, data: { ...serverResponses.me.data, phones: [] } }),
        );
      });

      expect(readPcSeat()).toBeNull();
    });

    it('읽을 수 없는 값이 남아 있으면 기억해 둔 것이 없는 것으로 본다', () => {
      for (const value of ['{', '"자리 3"', '{"label":"자리 3"}', '{"label":3,"number070":""}']) {
        window.localStorage.setItem(STORAGE_KEY, value);

        expect(readPcSeat()).toBeNull();
      }
    });
  });

  describe('번호가 다를 때', () => {
    it('경고 막대로 이 PC 의 키폰과 배정된 번호를 나란히 알린다. 기억해 둔 것은 바꾸지 않는다', async () => {
      storePcSeat(SEAT3);

      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '배정된 번호와 이 PC의 키폰 번호가 달라요이 PC: 자리 3 (070-1234-0003) · 배정: 자리 2 (070-1234-0002)',
      );
      expect(screen.getByRole('alert')).toHaveClass('infobar--warn');
      expect(within(screen.getByRole('alert')).queryByRole('button')).not.toBeInTheDocument();
      expect(readPcSeat()).toStrictEqual(SEAT3);
    });

    it('막지는 않는다. 프로그램은 배정된 번호의 키폰에 붙는다', async () => {
      storePcSeat(SEAT3);

      const app = await renderApp();

      expect(app.keyphone.getState().link).toBe('on');
      expect(desktop.sendKeyphone).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({ id: SEAT2.number070 }),
      );
    });

    it('키폰에 붙지 못했으면 그것부터 알린다. 서버와 끊겼으면 서버부터다', async () => {
      storePcSeat(SEAT3);
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'failed' });
      });
      const app = await renderApp();

      await pass(GIVE_UP_MS);
      expect(screen.getByRole('alert')).toHaveTextContent('키폰 연결 끊김');

      app.stomp.mode('down');
      app.stomp.drop();
      await pass(GIVE_UP_MS);

      expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김');
    });

    it('로그아웃하면 경고가 사라진다', async () => {
      storePcSeat(SEAT3);
      const app = await renderApp();

      await act(async () => {
        await app.auth.logout();
      });
      await pass();

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(readPcSeat()).toStrictEqual(SEAT3);
    });
  });

  describe('설정', () => {
    it('"이 PC의 키폰" 줄이 키폰 연결 아래에 있다. 번호가 같으면 그 자리만 적는다', async () => {
      await renderApp('/settings');

      const row = setting('이 PC의 키폰');
      expect(row).toHaveTextContent('이 PC의 키폰자리 2 · 070-1234-0002');
      expect(setting('키폰 연결').nextElementSibling).toBe(row);
      expect(within(row).queryByRole('button')).not.toBeInTheDocument();
    });

    it('번호가 다르면 그렇다고 적고, "배정된 번호로 바꾸기"를 누르면 이 PC 의 키폰을 내 번호로 바꿔 기억한다', async () => {
      storePcSeat(SEAT3);
      await renderApp('/settings');
      const row = setting('이 PC의 키폰');
      expect(row).toHaveTextContent('자리 3 · 070-1234-0003 · 배정된 번호와 달라요');
      expect(row.querySelector('.setting__desc')).toHaveClass('setting__desc--warn');

      fireEvent.click(within(row).getByRole('button', { name: '배정된 번호로 바꾸기' }));

      expect(readPcSeat()).toStrictEqual(SEAT2);
      expect(setting('이 PC의 키폰')).toHaveTextContent('이 PC의 키폰자리 2 · 070-1234-0002');
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('배정된 키폰이 없으면 이 줄이 없다', async () => {
      storePcSeat(SEAT3);
      await renderApp('/settings', (app) => {
        app.server.on('GET', ME, () =>
          json(200, { success: true, data: { ...serverResponses.me.data, phones: [] } }),
        );
      });

      expect(screen.queryByText('이 PC의 키폰')).not.toBeInTheDocument();
    });
  });
});
