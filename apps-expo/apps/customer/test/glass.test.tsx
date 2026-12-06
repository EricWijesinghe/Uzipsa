// customer_glass: on (the start since m36) the app is liquid glass; off keeps design v1.9's flat look.
import { describe, expect, it } from '@jest/globals';
import { screen, waitFor } from '@testing-library/react-native';
import { Text } from 'react-native';

import { PrimaryButton } from '@uzipsa/ui';
import { useGlass } from '@uzipsa/ui/src/glass/state';

import { CustomerGlass } from '../src/glass';
import { setup, type Server } from './harness';

function Probe() {
  return (
    <CustomerGlass>
      <Text>tier {useGlass().tier}</Text>
      <Inner />
    </CustomerGlass>
  );
}
function Inner() {
  return (
    <>
      <Text>inner {useGlass().tier}</Text>
      <PrimaryButton label="예약하기" onPress={() => undefined} />
    </>
  );
}

const server =
  (on: boolean): Server =>
  (call) =>
    `${call.method} ${call.path}` === 'GET /v1/features' ? { body: { customer_glass: on } } : undefined;

describe('customer_glass', () => {
  it('off: solid, the flat button of the design guide', async () => {
    await setup({ probe: Probe }, server(false), '/probe');
    expect(await screen.findByText('inner S')).toBeTruthy();
    const style = JSON.stringify(screen.getByRole('button', { name: '예약하기' }).props.style);
    expect(style).not.toContain('boxShadow');
  });

  it('a server that does not send the switch: glass, the default', async () => {
    await setup({ probe: Probe }, () => undefined, '/probe');
    await waitFor(() => expect(screen.getByText('inner G2')).toBeTruthy());
  });

  it('on: glass without Liquid Glass, and the button glows', async () => {
    await setup({ probe: Probe }, server(true), '/probe');
    await waitFor(() => expect(screen.getByText('inner G2')).toBeTruthy());
    expect(JSON.stringify(screen.toJSON())).toContain('rgba(47,107,227,0.55)');
  });
});
