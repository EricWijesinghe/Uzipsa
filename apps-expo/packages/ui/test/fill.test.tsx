import { describe, expect, it } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';
import { StyleSheet } from 'react-native';

import { PrimaryButton } from '../src/controls';
import { FillProvider } from '../src/fill';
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
