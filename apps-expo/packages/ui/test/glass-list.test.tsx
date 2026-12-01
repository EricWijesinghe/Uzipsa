import { describe, expect, it } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';
import { Text } from 'react-native';

import { mergeKept, rowStyle, SmoothList, type Kept } from '../src/glass';

const rows = (keys: string[]): Kept<string>[] => keys.map((k) => ({ key: k, item: k, leaving: false, appear: false }));
const id = (s: string) => s;
const view = (out: Kept<string>[]) => out.map((r) => (r.leaving ? `-${r.key}` : r.key));

describe('mergeKept', () => {
  it('keeps a row that left right where it was while it folds away', () => {
    expect(view(mergeKept(rows(['a', 'b', 'c']), ['a', 'c'], id))).toEqual(['a', '-b', 'c']);
    expect(view(mergeKept(rows(['a', 'b']), ['b'], id))).toEqual(['-a', 'b']);
    expect(view(mergeKept(rows(['a', 'b']), [], id))).toEqual(['-a', '-b']);
  });
  it('opens new rows in the order given and brings a leaving row back', () => {
    const out = mergeKept(rows(['a']), ['z', 'a'], id);
    expect(view(out)).toEqual(['z', 'a']);
    expect(out[0]?.appear).toBe(true);
    const back = mergeKept([{ key: 'a', item: 'a', leaving: true, appear: false }], ['a'], id);
    expect(view(back)).toEqual(['a']);
  });
});

describe('SmoothList', () => {
  it('renders the first rows at once and keeps a removed one mounted while it leaves', async () => {
    const list = (items: string[]) => (
      <SmoothList items={items} keyOf={id} rowHeight={40} render={(s) => <Text>{s}</Text>} />
    );
    const r = await render(list(['a', 'b']));
    expect(screen.getByText('a')).toBeTruthy();
    await r.rerender(list(['b']));
    // Still there (folding), hidden from screen readers.
    expect(screen.getByText('a', { includeHiddenElements: true })).toBeTruthy();
    expect(screen.queryByText('a')).toBeNull();
  });
});

describe('rowStyle', () => {
  it('glides height and opacity, and holds the height under reduce motion (opacity crossfade only)', () => {
    expect(rowStyle('entering', 48, false, 280, 196, 'web')).toMatchObject({
      height: 0,
      transitionProperty: 'height,opacity',
    });
    expect(rowStyle('shown', 48, false, 280, 196, 'web')).toMatchObject({
      height: 48,
      opacity: 1,
      transitionDuration: '280ms',
    });
    expect(rowStyle('exiting', 48, false, 280, 196, 'web')).toMatchObject({
      height: 0,
      opacity: 0,
      transitionDuration: '196ms',
    });
    for (const p of ['entering', 'shown', 'exiting'] as const) {
      expect(rowStyle(p, 48, true, 150, 105, 'web')).toMatchObject({ height: 48, transitionProperty: 'opacity' });
    }
  });
  it('lands on the end values without a transition off the web', () => {
    const s = rowStyle('shown', 48, false, 280, 196, 'ios');
    expect(s).toMatchObject({ height: 48, opacity: 1 });
    expect(s).not.toHaveProperty('transitionProperty');
  });
});
