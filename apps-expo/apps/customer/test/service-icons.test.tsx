// M14.1: icons the office set in the console show on the home row, 추천 서비스 and the group list.

import { describe, expect, it } from '@jest/globals';
import { screen, waitFor } from '@testing-library/react-native';

import { serviceIcon } from '@uzipsa/domain';
import type { FakeCall } from '@uzipsa/api/src/testing';

import GroupScreen from '../app/group/[code]';
import Home from '../app/(tabs)/index';
import { setup } from './harness';

const GROUP_ICON = 'https://api.test/v1/files/0123456789abcdef0123456789abcdef.png';
const KITCHEN_ICON = 'https://api.test/v1/files/fedcba9876543210fedcba9876543210.webp';

const server = (call: FakeCall) => {
  switch (`${call.method} ${call.path}`) {
    case 'GET /v1/service-groups':
      return {
        body: {
          groups: [
            {
              code: 'living',
              title: { ko: '거주 청소' },
              chooser: 'list',
              icon: GROUP_ICON,
              services: ['kitchen', 'bathroom'],
            },
            { code: 'moving', title: { ko: '이사 청소' }, chooser: 'list', icon: 'svc_move', services: ['bathroom'] },
          ],
        },
      };
    case 'GET /v1/services':
      return {
        body: [
          { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 }, content: { icon: KITCHEN_ICON } },
          { code: 'bathroom', pricing: { type: 'fixed', price: 59000, minutes: 90 } },
        ],
      };
    case 'GET /v1/content':
      return call.query.includes('kind=banner')
        ? { body: [{ id: 'b1', kind: 'banner', link: 'service/kitchen', title: { ko: '주방만 깔끔하게' } }] }
        : { body: [] };
    default:
      return undefined;
  }
};

/** Links of every expo-image on screen (host props: `source` is a list of `{ uri }`). */
const imageUris = (): string[] => {
  const out: string[] = [];
  const walk = (n: unknown): void => {
    if (Array.isArray(n)) return n.forEach(walk);
    if (!n || typeof n !== 'object') return;
    const node = n as { props?: { source?: unknown }; children?: unknown };
    const src = node.props?.source;
    if (Array.isArray(src)) for (const x of src as { uri?: unknown }[]) if (typeof x?.uri === 'string') out.push(x.uri);
    walk(node.children);
  };
  walk(screen.toJSON());
  return out;
};

describe('service icons from the console', () => {
  it('falls back to the bundled art when a service has none', () => {
    expect(serviceIcon({ code: 'bathroom' })).toBe('svc_bathroom');
    expect(serviceIcon({ code: 'bathroom', content: { icon: '' } })).toBe('svc_bathroom');
    expect(serviceIcon({ code: 'kitchen', content: { icon: KITCHEN_ICON } })).toBe(KITCHEN_ICON);
  });

  it('shows the group own icon in the home row and the service icon in 추천 서비스', async () => {
    await setup({ index: Home }, server, '/');
    expect(await screen.findByText('거주 청소')).toBeTruthy();
    await waitFor(() => expect(imageUris()).toEqual(expect.arrayContaining([GROUP_ICON, KITCHEN_ICON])));
  });

  it('shows the service icon in the group list', async () => {
    await setup({ 'group/[code]': GroupScreen }, server, '/group/living');
    await waitFor(() => expect(imageUris()).toContain(KITCHEN_ICON));
  });
});
