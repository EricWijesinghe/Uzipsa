import { describe, expect, it } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';
import { StyleSheet } from 'react-native';

import { PrimaryButton } from '../src/controls';
import { FillProvider, ownerFill } from '../src/fill';
import { light } from '../src/tokens';

const button = async (fill?: string | null) => {
  await render(
    <FillProvider fill={fill}>
      <PrimaryButton label="결제하기" onPress={() => undefined} />
    </FillProvider>,
  );
  const pressable = screen.getByRole('button', { name: '결제하기' });
  const label = screen.getByText('결제하기');
  return {
    background: StyleSheet.flatten(pressable.props.style).backgroundColor as string,
    color: StyleSheet.flatten(label.props.style).color as string,
  };
};

describe('FillProvider', () => {
  it('paints buttons with the owner fill and a label that reads on it', async () => {
    expect(await button('#0D47A1')).toEqual({ background: '#0D47A1', color: '#FFFFFF' });
    expect(await button('#2196F3')).toEqual({ background: '#2196F3', color: light.ink });
  });
  it('keeps the design fill for a missing or malformed colour', async () => {
    for (const fill of [undefined, null, 'cyan', '#12345']) {
      expect(await button(fill)).toEqual({ background: light.fill, color: '#FFFFFF' }); // white on the design blue
    }
  });
});

describe('ownerFill', () => {
  it('takes 버튼 채움 when set, else the 대표색 as before the split', () => {
    expect(ownerFill({ primary_color: '#1F4FD1', fill_color: '#2F6BE3' })).toBe('#2F6BE3');
    expect(ownerFill({ primary_color: '#1F4FD1' })).toBe('#1F4FD1');
    expect(ownerFill({ primary_color: '#1F4FD1', fill_color: '' })).toBe('#1F4FD1');
    expect(ownerFill({ primary_color: '#1F4FD1', fill_color: 'sky' })).toBe('#1F4FD1');
    expect(ownerFill({ fill_color: '#00BCD4' })).toBe('#00BCD4');
    expect(ownerFill({ primary_color: 'blue' })).toBeNull();
    expect(ownerFill(undefined)).toBeNull();
  });
});
