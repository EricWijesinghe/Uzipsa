import { describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import VaultScreen, { REVEAL_SECONDS, shareSummary, toggleShare } from '../src/screens/vault';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const wifi = {
  id: 'v1',
  kind: 'login',
  title: '사무실 와이파이',
  url: null,
  username: 'office',
  file_name: null,
  updated_at: '2026-12-01T00:00:00Z',
};
const managed = { ...wifi, editable: true, shares: [{ scope: 'role', ref: 'team' }] };
const consultant = { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true };

const routes = (items: unknown[], opts: { on?: boolean; developer?: boolean } = {}) => ({
  ...STEP_UP,
  'GET /v1/admin/features': {
    features: { company_vault: opts.on ?? true },
    viewer_is_developer: opts.developer ?? false,
  },
  'GET /v1/staff/vault/items': { items },
  'POST /v1/staff/vault/items/v1/reveal': needsStepUp({ secret: 'pw-1234' }),
  'PUT /v1/admin/vault/items/v1/shares': { ok: true, shares: 2 },
  'GET /v1/admin/staff': [consultant],
  'GET /v1/admin/assign/board': fail(404, 'not_found'),
});

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('vault logic', () => {
  it('toggles a share without duplicates and sums them up', () => {
    const one = toggleShare([], { scope: 'role', ref: 'staff' }, true);
    expect(toggleShare(one, { scope: 'role', ref: 'staff' }, true)).toEqual([{ scope: 'role', ref: 'staff' }]);
    expect(toggleShare(one, { scope: 'role', ref: 'staff' }, false)).toEqual([]);
    expect(shareSummary(t, [])).toBe(t('vltNotShared'));
    expect(shareSummary(t, one)).toBe(t('vltSharedWith', { n: 1 }));
  });
});

describe('회사 금고', () => {
  it('shows a consultant a shared secret after the step-up, then hides it again', async () => {
    jest.useFakeTimers();
    try {
      const { calls } = await mount(<VaultScreen />, routes([wifi]), 'staff_consultant');
      expect(await screen.findByText('사무실 와이파이')).toBeTruthy();
      expectAccessiblePressables();
      expect(screen.queryByRole('button', { name: t('vltAdd') })).toBeNull();
      expect(screen.queryByRole('button', { name: t('vltShare') })).toBeNull();
      await fireEvent.press(screen.getByRole('button', { name: t('vltShow') }));
      await stepUp();
      expect(await screen.findByText('pw-1234')).toBeTruthy();
      expect(sent(calls, 'POST /v1/staff/vault/items/v1/reveal').at(-1)?.headers.get('X-Step-Up')).toBe('su1');
      // One tick a second, each scheduled after the last render.
      for (let i = 0; i <= REVEAL_SECONDS; i++) {
        await act(async () => {
          jest.advanceTimersByTime(1000);
        });
      }
      await waitFor(() => expect(screen.queryByText('pw-1234')).toBeNull());
    } finally {
      jest.useRealTimers();
    }
  });

  it('lets an admin share only below admins', async () => {
    const { calls } = await mount(<VaultScreen />, routes([managed]));
    expect(await screen.findByText('사무실 와이파이')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByRole('button', { name: t('vltAdd') })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('vltShare') }));
    expect(await screen.findByText(t('vltShareTitle'))).toBeTruthy();
    expect(screen.queryByLabelText(t('vltToAdmins'))).toBeNull();
    await fireEvent(await screen.findByLabelText('김상담'), 'valueChange', true);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/vault/items/v1/shares')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/vault/items/v1/shares')[0]?.body).toEqual({
      shares: [
        { scope: 'role', ref: 'team' },
        { scope: 'staff', ref: 's1' },
      ],
    });
  });

  it('says the vault is off to everyone but the developer', async () => {
    const { calls } = await mount(<VaultScreen />, routes([wifi], { on: false }));
    expect(await screen.findByText(t('vltOff'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/staff/vault/items')).toHaveLength(0);
  });

  it('opens for the developer while off, with the key rotation', async () => {
    await mount(<VaultScreen />, routes([managed], { on: false, developer: true }));
    expect(await screen.findByText('사무실 와이파이')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getAllByText(t('vltRotate')).length).toBeGreaterThan(0);
  });
});
