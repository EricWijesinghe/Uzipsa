import { describe, expect, it, jest } from '@jest/globals';
import { act, render, screen } from '@testing-library/react-native';
import { Text } from 'react-native';

import { Show } from '../src/kit';

describe('Show', () => {
  it('mounts on show, keeps the last children through the exit fade, then unmounts', async () => {
    jest.useFakeTimers();
    try {
      const view = await render(
        <Show when={false}>
          <Text>a</Text>
        </Show>,
      );
      expect(screen.queryByText('a')).toBeNull();

      await view.rerender(
        <Show when>
          <Text>b</Text>
        </Show>,
      );
      expect(screen.getByText('b')).toBeTruthy();

      // Hidden: what it last showed stays for the fade, not the new (hidden) children.
      await view.rerender(
        <Show when={false}>
          <Text>c</Text>
        </Show>,
      );
      expect(screen.getByText('b', { includeHiddenElements: true })).toBeTruthy();
      expect(screen.queryByText('c', { includeHiddenElements: true })).toBeNull();

      await act(async () => {
        jest.advanceTimersByTime(1_000);
      });
      expect(screen.queryByText('b', { includeHiddenElements: true })).toBeNull();
    } finally {
      jest.useRealTimers();
    }
  });
});
