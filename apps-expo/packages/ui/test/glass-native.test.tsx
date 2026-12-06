// The 3.1.0 store apps carry neither ExpoGlassEffect nor ExpoBlur: a phone update must draw the translucent fallback
// there, without loading either package, and the real views where the app has them.
import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';
import type { ReactTestRendererJSON } from 'react-test-renderer';
import { StyleSheet, Text } from 'react-native';

import { GlassHeader, GlassProvider, GlassSheet, GlassSurface, GlassTabBar, useGlass } from '../src/glass';

const mockMissing = new Set<string>();
const mockLoaded = new Set<string>();
jest.mock('expo-modules-core', () => {
  const real = jest.requireActual<typeof import('expo-modules-core')>('expo-modules-core');
  return {
    ...real,
    requireOptionalNativeModule: (name: string) =>
      mockMissing.has(name) ? null : real.requireOptionalNativeModule(name),
  };
});
jest.mock('expo-blur', () => {
  mockLoaded.add('expo-blur');
  return jest.requireActual('expo-blur');
});
jest.mock('expo-glass-effect', () => {
  mockLoaded.add('expo-glass-effect');
  return jest.requireActual('expo-glass-effect');
});

function Tier() {
  return <Text>{useGlass().tier}</Text>;
}

const kit = (
  <GlassProvider>
    <Tier />
    <GlassHeader>
      <Text>머리</Text>
    </GlassHeader>
    <GlassTabBar>
      <Text>탭</Text>
    </GlassTabBar>
    <GlassSurface material="bar" testID="bar">
      <Text>막대</Text>
    </GlassSurface>
    <GlassSheet visible title="필터" closeLabel="닫기" onClose={() => undefined}>
      <Text>내용</Text>
    </GlassSheet>
  </GlassProvider>
);

/** Every host component type in the rendered tree. */
function hostTypes(): string[] {
  const out: string[] = [];
  const walk = (n: ReactTestRendererJSON | ReactTestRendererJSON[] | string | null) => {
    if (!n || typeof n === 'string') return;
    if (Array.isArray(n)) return n.forEach(walk);
    out.push(n.type);
    (n.children ?? []).forEach(walk);
  };
  walk(screen.toJSON() as ReactTestRendererJSON);
  return out;
}

const live = (types: string[]) => types.filter((t) => /Blur|Glass/.test(t));

describe('glass on an app built without the native glass', () => {
  beforeEach(() => {
    mockMissing.clear();
    mockMissing.add('ExpoGlassEffect').add('ExpoBlur');
  });

  it('draws the tint and highlight on the header, tab bar and sheet, and never loads either package', async () => {
    await render(kit);
    expect(await screen.findByText('G2')).toBeTruthy();
    for (const t of ['머리', '탭', '막대', '내용']) expect(screen.getByText(t)).toBeTruthy();
    expect(live(hostTypes())).toEqual([]);
    const bar = StyleSheet.flatten(screen.getByTestId('bar').props.style);
    expect(bar.backgroundColor).toMatch(/rgba\(255, ?255, ?255/);
    expect(String(bar.backgroundImage)).toContain('gradient');
    expect([...mockLoaded]).toEqual([]);
  });
});

describe('glass on an app built with the native glass', () => {
  beforeEach(() => mockMissing.clear());

  it('uses Liquid Glass when the app has it', async () => {
    await render(kit);
    expect(await screen.findByText('G1')).toBeTruthy();
    expect(live(hostTypes()).length).toBeGreaterThan(0);
    expect(mockLoaded.has('expo-glass-effect')).toBe(true);
  });

  it('uses the live blur on older iOS when only expo-blur is there', async () => {
    mockMissing.add('ExpoGlassEffect');
    await render(kit);
    expect(await screen.findByText('G2')).toBeTruthy();
    expect(live(hostTypes()).length).toBeGreaterThan(0);
    expect(mockLoaded.has('expo-blur')).toBe(true);
  });
});
