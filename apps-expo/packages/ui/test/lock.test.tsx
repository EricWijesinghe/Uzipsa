import { describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, screen } from '@testing-library/react-native';
import { AppState, Text } from 'react-native';

import { LockGate, RELOCK_MS, UnlockSetup, type LockKind, type LockLike } from '../src';

const LABELS = { title: '잠김', pinHint: 'PIN', wrong: '틀림', biometric: '지문', prompt: '해제' };

function fakeLock(kind: LockKind, pin = '482913', bio = false) {
  const lock: LockLike & { pins: string[] } = {
    pins: [],
    kind: async () => kind,
    tryPin: async (p) => {
      lock.pins.push(p);
      return p === pin ? 'ok' : 'wrong';
    },
    tryBiometric: async () => bio,
  };
  return lock;
}

const app = <Text>앱 화면</Text>;

describe('LockGate', () => {
  it('shows the app at once without a lock or while signed out', async () => {
    await render(
      <LockGate lock={fakeLock('none')} active labels={LABELS}>
        {app}
      </LockGate>,
    );
    expect(await screen.findByText('앱 화면')).toBeTruthy();
    await render(
      <LockGate lock={fakeLock('pin')} active={false} labels={LABELS}>
        {app}
      </LockGate>,
    );
    expect(screen.getAllByText('앱 화면').length).toBeGreaterThan(0);
  });

  it('asks for the PIN, says when it is wrong, and opens on the right one', async () => {
    const lock = fakeLock('pin');
    await render(
      <LockGate lock={lock} active labels={LABELS}>
        {app}
      </LockGate>,
    );
    const field = await screen.findByTestId('lock-pin');
    expect(screen.queryByText('앱 화면')).toBeNull();
    await fireEvent.changeText(field, '111111');
    expect(screen.getByText('틀림')).toBeTruthy();
    await fireEvent.changeText(field, '48291');
    expect(lock.pins).toEqual(['111111']);
    await fireEvent.changeText(field, '482913');
    expect(screen.getByText('앱 화면')).toBeTruthy();
  });

  it('opens with the fingerprint prompt it starts by itself', async () => {
    await render(
      <LockGate lock={fakeLock('biometric', '482913', true)} active labels={LABELS}>
        {app}
      </LockGate>,
    );
    expect(await screen.findByText('앱 화면')).toBeTruthy();
  });

  it('locks again after a minute in the background, not after a glance away', async () => {
    const listeners: ((s: string) => void)[] = [];
    const spy = jest.spyOn(AppState, 'addEventListener').mockImplementation((_e, fn) => {
      listeners.push(fn as (s: string) => void);
      return { remove: () => undefined } as ReturnType<typeof AppState.addEventListener>;
    });
    let now = 0;
    const lock = fakeLock('pin');
    await render(
      <LockGate lock={lock} active labels={LABELS} now={() => now}>
        {app}
      </LockGate>,
    );
    await fireEvent.changeText(await screen.findByTestId('lock-pin'), '482913');
    const emit = async (s: string) => act(async () => listeners.forEach((l) => l(s)));
    await emit('background');
    now = RELOCK_MS - 1;
    await emit('active');
    expect(screen.getByText('앱 화면')).toBeTruthy();
    await emit('background');
    now += RELOCK_MS;
    await emit('active');
    expect(await screen.findByTestId('lock-pin')).toBeTruthy();
    spy.mockRestore();
  });
});

describe('UnlockSetup', () => {
  const labels = {
    state: { none: '없음', pin: 'PIN 잠김', biometric: '지문 잠김' },
    setPin: 'PIN 정하기',
    pin: '새 PIN',
    pinAgain: '한 번 더',
    mismatch: '달라요',
    save: '저장',
    biometric: '지문도',
    off: '끄기',
  };

  it('takes the same six digits twice before saving', async () => {
    const onPin = jest.fn();
    await render(
      <UnlockSetup
        kind="none"
        biometricAvailable
        labels={labels}
        onPin={onPin}
        onBiometric={jest.fn()}
        onOff={jest.fn()}
      />,
    );
    expect(screen.queryByText('끄기')).toBeNull();
    expect(screen.queryByText('지문도')).toBeNull();
    await fireEvent.press(screen.getByText('PIN 정하기'));
    await fireEvent.changeText(screen.getByTestId('setup-pin'), '48-29-13');
    await fireEvent.changeText(screen.getByTestId('setup-pin-again'), '482914');
    expect(screen.getByText('달라요')).toBeTruthy();
    await fireEvent.press(screen.getByText('저장'));
    expect(onPin).not.toHaveBeenCalled();
    await fireEvent.changeText(screen.getByTestId('setup-pin-again'), '482913');
    await fireEvent.press(screen.getByText('저장'));
    expect(onPin).toHaveBeenCalledWith('482913');
  });

  it('offers the fingerprint over a PIN only where the phone has one, and turning off', async () => {
    const onBiometric = jest.fn();
    const onOff = jest.fn();
    const { rerender } = await render(
      <UnlockSetup
        kind="pin"
        biometricAvailable
        labels={labels}
        onPin={jest.fn()}
        onBiometric={onBiometric}
        onOff={onOff}
      />,
    );
    await fireEvent.press(screen.getByText('지문도'));
    await fireEvent.press(screen.getByText('끄기'));
    expect(onBiometric).toHaveBeenCalledTimes(1);
    expect(onOff).toHaveBeenCalledTimes(1);
    await rerender(
      <UnlockSetup
        kind="pin"
        biometricAvailable={false}
        labels={labels}
        onPin={jest.fn()}
        onBiometric={onBiometric}
        onOff={onOff}
      />,
    );
    expect(screen.queryByText('지문도')).toBeNull();
  });
});
