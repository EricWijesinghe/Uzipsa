// The shared buttons, toast and switch outside a glass provider: the customer app with customer_glass off, and the
// console or team app with transparency off. The snapshot was recorded from the code before liquid glass existed, so
// any drift in today's look fails here.
import { describe, expect, it } from '@jest/globals';
import { act, render, screen } from '@testing-library/react-native';
import { useEffect } from 'react';

import { PrimaryButton, SecondaryButton, ToastProvider, useToast } from '../src';

const noop = () => undefined;

function Toaster() {
  const toast = useToast();
  useEffect(() => toast('저장했어요'), [toast]);
  return null;
}

describe('without glass', () => {
  it('draws the buttons as before', async () => {
    await render(
      <>
        <PrimaryButton label="예약하기" onPress={noop} />
        <PrimaryButton label="추가" onPress={noop} compact />
        <PrimaryButton label="삭제" onPress={noop} danger />
        <PrimaryButton label="끔" onPress={noop} disabled />
        <SecondaryButton label="다시 시도" onPress={noop} />
      </>,
    );
    expect(screen.toJSON()).toMatchSnapshot();
  });

  it('draws the toast as before', async () => {
    await render(
      <ToastProvider>
        <Toaster />
      </ToastProvider>,
    );
    await act(async () => undefined);
    expect(screen.toJSON()).toMatchSnapshot();
  });
});
