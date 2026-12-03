import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { DeveloperGuardSection } from '../src/sections/dev';
import { mount, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const features = { 'GET /v1/admin/features': { features: { customer_web_expo: false }, viewer_is_developer: true } };

describe('새 고객 웹앱 (M6.1)', () => {
  it('checks the Expo build on the web server and says whether the switch may go on', async () => {
    const { calls } = await mount(<DeveloperGuardSection />, {
      ...features,
      'POST /v1/admin/customer-web/check': { ok: true, shell: true, health: true },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cwTest') }));
    expect(await screen.findByText(t('cwTestOk'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/admin/customer-web/check')).toHaveLength(1);
  });

  it('warns when the web server lacks the build', async () => {
    await mount(<DeveloperGuardSection />, {
      ...features,
      'POST /v1/admin/customer-web/check': { ok: false, shell: false, health: true },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cwTest') }));
    expect(await screen.findByText(t('cwTestFail'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('says to run the check first when the switch is refused', async () => {
    const refused = (c: FakeCall) =>
      c.headers.get('X-Step-Up') === 'su1'
        ? { status: 409, body: { error: { code: 'web_selftest_required' } } }
        : { status: 403, body: { error: { code: 'stepup_required' } } };
    const { calls } = await mount(<DeveloperGuardSection />, {
      ...STEP_UP,
      ...features,
      'PUT /v1/admin/features/customer_web_expo': refused,
    });
    await fireEvent(await screen.findByLabelText(t('cwSwitch')), 'valueChange', true);
    await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
    await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/features/customer_web_expo').at(-1)?.body).toEqual({ on: true }),
    );
    expect(await screen.findByText(t('err_web_selftest_required'))).toBeTruthy();
    expectAccessiblePressables();
  });
});
