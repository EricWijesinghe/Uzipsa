import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { HostJob } from '@uzipsa/api/src/dev';
import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { LegacyConsoleLink } from '../src/kit';
import { DeveloperGuardSection } from '../src/sections/dev';
import { DevHostCard } from '../src/sections/dev/devhost';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const job = (over: Partial<HostJob> = {}): HostJob => ({
  id: 'new',
  kind: 'devhost-set',
  arg: '',
  state: 'queued',
  step: null,
  created_at: '2030-01-10T01:00:00Z',
  ...over,
});

const jobRoute = (c: FakeCall) =>
  c.headers.get('X-Step-Up') === 'su1'
    ? { status: 202, body: job({ arg: (c.body as { arg: string }).arg }) }
    : { status: 403 };

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('개발자 주소 (M5.3)', () => {
  it('sets dev.<domain> by default with the password first, then offers the new address', async () => {
    const { calls } = await mount(<DevHostCard />, {
      ...STEP_UP,
      'GET /v1/admin/domains': { current: 'myshop.co.kr', aliases: [], checklist: [] },
      'POST /v1/admin/host/jobs': jobRoute,
      'GET /v1/admin/host/jobs/new': job({ arg: 'dev.myshop.co.kr', state: 'ok' }),
    });
    await screen.findByPlaceholderText('dev.myshop.co.kr');
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[0]?.body).toEqual({ kind: 'devhost-set', arg: 'dev.myshop.co.kr' });
    expect(await screen.findByText(t('dvhDone'))).toBeTruthy();
    expect(screen.getByRole('button', { name: t('dvhOpen') })).toBeTruthy();
  });

  it('refuses the service address itself and sends nothing', async () => {
    const { calls } = await mount(<DevHostCard />, {
      'GET /v1/admin/domains': { current: 'myshop.co.kr', aliases: [], checklist: [] },
    });
    await fireEvent.changeText(await screen.findByLabelText(t('dvhTitle')), 'myshop.co.kr');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cRbWorkInvalid', { domain: 'myshop.co.kr' }))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(0);
  });

  it('says why closing the former console failed off the developer host', async () => {
    const refused = (c: FakeCall) =>
      c.headers.get('X-Step-Up') === 'su1'
        ? { status: 409, body: { error: { code: 'dev_host_required' } } }
        : { status: 403, body: { error: { code: 'stepup_required' } } };
    const { calls } = await mount(<DeveloperGuardSection />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: { legacy_admin_off: false }, viewer_is_developer: true },
      'PUT /v1/admin/features/legacy_admin_off': refused,
    });
    await fireEvent(await screen.findByLabelText(t('legacyOffSwitch')), 'valueChange', true);
    await stepUp();
    expect(await screen.findByText(t('legacyOffDevHost'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'PUT /v1/admin/features/legacy_admin_off').at(-1)?.body).toEqual({ on: true });
  });

  it('turns the former console back on from anywhere', async () => {
    const { calls } = await mount(<DeveloperGuardSection />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: { legacy_admin_off: true }, viewer_is_developer: true },
      'PUT /v1/admin/features/legacy_admin_off': needsStepUp({ features: { legacy_admin_off: false } }),
    });
    await fireEvent(await screen.findByLabelText(t('legacyOffSwitch')), 'valueChange', false);
    await stepUp();
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/features/legacy_admin_off').at(-1)?.body).toEqual({ on: false }),
    );
  });

  it('drops the links to the former console once it is closed', async () => {
    await mount(<LegacyConsoleLink />, { 'GET /v1/admin/features': { features: { legacy_admin_off: false } } });
    expect(await screen.findByRole('button', { name: t('legacyConsole') })).toBeTruthy();
    expectAccessiblePressables();
    await mount(<LegacyConsoleLink />, { 'GET /v1/admin/features': { features: { legacy_admin_off: true } } });
    await waitFor(() => expect(screen.queryByRole('button', { name: t('legacyConsole') })).toBeNull());
  });
});
