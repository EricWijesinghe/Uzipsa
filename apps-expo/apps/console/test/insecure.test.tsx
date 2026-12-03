import { describe, expect, it, jest } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import Login from '../app/login';
import { t } from './harness';

jest.mock('@uzipsa/api', () => ({
  ...jest.requireActual<typeof import('@uzipsa/api')>('@uzipsa/api'),
  secureStorageReady: () => false,
}));

describe('console on a plain-http address', () => {
  it('asks for the https address instead of showing a sign-in that cannot keep the session', async () => {
    const { api } = fakeApi(() => undefined, 'console');
    await render(
      <ApiProvider api={api}>
        <Login />
      </ApiProvider>,
    );
    expect(await screen.findByText(t('webInsecureTitle'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByLabelText(t('cPassword'))).toBeNull();
  });
});
