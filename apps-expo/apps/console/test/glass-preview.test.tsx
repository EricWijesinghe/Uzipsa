import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen } from '@testing-library/react-native';

import { GlassProvider } from '@uzipsa/ui/src/glass';

import { findSection, groupsFor } from '../src/nav';
import { DEV_SCREENS } from '../src/sections/dev';
import GlassPreviewScreen from '../src/sections/dev/glass-preview';
import { mount, t } from './harness';

describe('glass preview', () => {
  it('is listed and routed for the developer only', () => {
    const slugs = (role: string, dev: boolean) =>
      groupsFor(role, {}, dev).flatMap((g) => g.sections.map((s) => s.slug));
    expect(slugs('staff_admin', true)).toContain('glass-preview');
    expect(slugs('staff_admin', false)).not.toContain('glass-preview');
    expect(findSection('glass-preview', 'staff_consultant', {}, true)).toBeUndefined();
    expect(DEV_SCREENS['glass-preview']).toBe(GlassPreviewScreen);
  });

  it('shows every control of the reference board on glass, and they work', async () => {
    await mount(
      <GlassProvider>
        <GlassPreviewScreen />
      </GlassProvider>,
      {},
    );
    for (const name of ['gpPrimary', 'gpSecondary', 'gpPower', 'gpAdd', 'gpPro', 'gpShowToast'] as const)
      expect(screen.getByRole('button', { name: t(name) })).toBeTruthy();
    expect(screen.getByText(t('gpToast'))).toBeTruthy();
    expect(screen.getByText(t('gpState', { tier: 'G1', motion: t('gpMotionOn') }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('switch', { name: t('gpToggle') }));
    expect(screen.getByRole('switch', { name: t('gpToggle') }).props.accessibilityState).toMatchObject({
      checked: false,
    });
    await fireEvent.press(screen.getByRole('tab', { name: t('gpTab_two') }));
    expect(screen.getByRole('tab', { name: t('gpTab_two') }).props.accessibilityState).toMatchObject({
      selected: true,
    });
    await fireEvent.press(screen.getByRole('button', { name: t('gpPro') }));
    expect(await screen.findByText(t('gpSheetBody'))).toBeTruthy();
  });

  it('shows the solid look outside glass', async () => {
    await mount(<GlassPreviewScreen />, {});
    expect(screen.getByText(t('gpState', { tier: 'S', motion: t('gpMotionOn') }))).toBeTruthy();
  });
});
