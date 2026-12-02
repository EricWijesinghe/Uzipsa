import { serverResponses } from '@desk/api/testing';
import { UiProvider } from '@desk/ui';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { RecordingsContext } from '../recordings/recordings-context';
import { desktop } from '../test-setup';

import { RecordingSection } from './RecordingSection';

import type { RecordingsStore } from '../recordings/recordings-store';
import type { CallRecording, CallStatus } from '@desk/api';

const FILE = '3882-01012345678_20261110140506_mix.wav';
// 자리 1 의 PC 가 서버에 남긴 녹음 기록.
const AT_SEAT1: CallRecording = {
  id: 7,
  phone: { id: 10, label: '자리 1', number070: '07012340001' },
  fileName: FILE,
  reportedAt: new Date('2026-11-10T14:08:40+09:00'),
};

interface Shown {
  readonly status?: CallStatus;
  readonly recordings?: readonly CallRecording[];
  // 이 PC 의 프로그램이 방금 찾아 둔 파일.
  readonly justFound?: string;
}

async function show({
  status = 'ANSWERED',
  recordings = [],
  justFound,
}: Shown = {}): Promise<void> {
  const store: RecordingsStore = {
    getState: () => ({ files: new Map(justFound === undefined ? [] : [[101, justFound]]) }),
    subscribe: () => () => undefined,
    track: () => undefined,
    dispose: () => undefined,
  };
  // 상태를 한 번만 만들어 돌려준다(같은 값을 줘야 화면이 다시 그리지 않는다).
  const state = store.getState();
  render(
    <UiProvider>
      <RecordingsContext value={{ ...store, getState: () => state }}>
        <RecordingSection callId={101} status={status} recordings={recordings} />
      </RecordingsContext>
    </UiProvider>,
  );
  // 이 PC 에 파일이 있는지 살피고, 있으면 읽어 올 때까지.
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
    await Promise.resolve();
  });
}

// 이 PC 의 녹취 폴더에 그 파일이 있다.
function fileIsHere(): void {
  desktop.hasRecording.mockResolvedValue(true);
  desktop.readRecording.mockResolvedValue(new Uint8Array([82, 73, 70, 70]));
}

function audio(): HTMLAudioElement {
  const element = document.querySelector('audio');
  if (element === null) {
    throw new Error('소리를 트는 요소가 없다');
  }
  return element;
}

// 3분 12초짜리 녹음을 읽어 들인 것으로 한다.
function loaded(seconds = 192): void {
  Object.defineProperty(audio(), 'duration', { value: seconds, configurable: true });
  fireEvent.loadedMetadata(audio());
}

function bar(): HTMLElement {
  return screen.getByRole('slider', { name: '재생 위치' });
}

describe('녹취', () => {
  let playing = false;

  beforeEach(() => {
    playing = false;
    // jsdom 은 소리를 틀지 못한다. 트는 척만 하고 화면이 듣는 이벤트를 보낸다.
    vi.spyOn(HTMLMediaElement.prototype, 'play').mockImplementation(async function play(
      this: HTMLMediaElement,
    ) {
      playing = true;
      fireEvent.play(this);
      return Promise.resolve();
    });
    vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(function pause(
      this: HTMLMediaElement,
    ) {
      playing = false;
      fireEvent.pause(this);
    });
    vi.spyOn(HTMLMediaElement.prototype, 'paused', 'get').mockImplementation(() => !playing);
    Object.defineProperty(URL, 'createObjectURL', { value: () => 'blob:rec', configurable: true });
    Object.defineProperty(URL, 'revokeObjectURL', { value: () => undefined, configurable: true });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  describe('어디에 있는가', () => {
    it('녹음 기록이 없으면: 받은 통화는 "녹음 없음", 받지 않은 통화는 "없음"', async () => {
      await show();
      expect(screen.getByText('녹음 없음')).toBeInTheDocument();
      expect(desktop.hasRecording).not.toHaveBeenCalled();
    });

    it('받지 않은 통화는 "없음"이다', async () => {
      await show({ status: 'MISSED' });

      expect(screen.getByText('없음')).toBeInTheDocument();
    });

    it('다른 PC 에 있으면 어느 자리의 PC 인지 알린다', async () => {
      await show({ recordings: [AT_SEAT1] });

      expect(screen.getByText('자리 1 PC에 있어요')).toBeInTheDocument();
      expect(desktop.hasRecording).toHaveBeenCalledExactlyOnceWith(FILE);
      expect(screen.queryByRole('button', { name: '재생' })).not.toBeInTheDocument();
    });

    it('이 PC 에 있으면 재생기를 보인다. 녹음의 길이를 알면 제목 옆에 적는다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });

      expect(screen.getByRole('button', { name: '재생' })).toBeEnabled();
      expect(desktop.readRecording).toHaveBeenCalledExactlyOnceWith(FILE);
      expect(screen.queryByText(/PC에 있어요/)).not.toBeInTheDocument();

      loaded();

      expect(screen.getByText('3분 12초')).toHaveClass('section__meta');
      expect(bar()).toHaveAttribute('aria-valuemax', '192');
    });

    it('서버에 기록이 닿기 전이어도, 이 PC 가 방금 찾아 둔 파일이면 들을 수 있다', async () => {
      fileIsHere();
      await show({ justFound: FILE });

      expect(screen.getByRole('button', { name: '재생' })).toBeInTheDocument();
    });

    it('견본 응답의 녹음 기록도 읽는다', async () => {
      const [sample] = serverResponses.callDetail.data.recordings;

      await show({
        recordings: [{ ...AT_SEAT1, fileName: sample?.fileName ?? '', phone: AT_SEAT1.phone }],
      });

      expect(desktop.hasRecording).toHaveBeenCalledExactlyOnceWith(sample?.fileName);
    });
  });

  describe('재생기', () => {
    it('재생을 누르면 틀고 단추가 "멈춤"으로 바뀐다. 다시 누르면 멈춘다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });
      loaded();

      fireEvent.click(screen.getByRole('button', { name: '재생' }));
      expect(screen.getByRole('button', { name: '멈춤' })).toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: '멈춤' }));

      expect(screen.getByRole('button', { name: '재생' })).toBeInTheDocument();
    });

    it('트는 동안 지나간 시간을 적고 막대를 채운다. 끝까지 가면 다시 "재생"이다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });
      loaded();
      fireEvent.click(screen.getByRole('button', { name: '재생' }));

      audio().currentTime = 96;
      fireEvent.timeUpdate(audio());

      expect(screen.getByText('1:36')).toHaveClass('rec-player__time');
      expect(bar()).toHaveAttribute('aria-valuenow', '96');
      expect(bar().querySelector('i')).toHaveStyle({ width: '50%' });

      fireEvent.ended(audio());

      expect(screen.getByRole('button', { name: '재생' })).toBeInTheDocument();
    });

    it('막대에서 화살표 키로 5초씩 옮기고, 스페이스로 틀고 멈춘다. 처음과 끝을 넘지 않는다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });
      loaded();

      fireEvent.keyDown(bar(), { key: 'ArrowRight' });
      fireEvent.keyDown(bar(), { key: 'ArrowRight' });
      expect(audio().currentTime).toBe(10);
      fireEvent.keyDown(bar(), { key: 'ArrowLeft' });
      fireEvent.keyDown(bar(), { key: 'ArrowLeft' });
      fireEvent.keyDown(bar(), { key: 'ArrowLeft' });
      expect(audio().currentTime).toBe(0);

      fireEvent.keyDown(bar(), { key: ' ' });

      expect(screen.getByRole('button', { name: '멈춤' })).toBeInTheDocument();
    });

    it('막대를 누르면 그 자리로 간다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });
      loaded();
      vi.spyOn(bar(), 'getBoundingClientRect').mockReturnValue(new DOMRect(100, 0, 200, 20));

      fireEvent.click(bar(), { clientX: 150 });

      expect(audio().currentTime).toBe(48);
    });

    it('빠르기는 1배 · 1.5배 · 2배를 돈다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });

      fireEvent.click(screen.getByRole('button', { name: '1배' }));
      expect(audio().playbackRate).toBe(1.5);
      fireEvent.click(screen.getByRole('button', { name: '1.5배' }));
      expect(audio().playbackRate).toBe(2);
      fireEvent.click(screen.getByRole('button', { name: '2배' }));

      expect(audio().playbackRate).toBe(1);
      expect(screen.getByRole('button', { name: '1배' })).toBeInTheDocument();
    });

    it('"폴더에서 보기"는 탐색기에서 그 파일의 자리를 보인다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });

      fireEvent.click(screen.getByRole('button', { name: '폴더에서 보기' }));

      expect(desktop.openRecordingFolder).toHaveBeenCalledExactlyOnceWith(FILE);
    });

    it('틀 수 없는 소리 형식이면 그렇다고 적는다. 폴더에서 보기는 남는다', async () => {
      fileIsHere();
      await show({ recordings: [AT_SEAT1] });

      fireEvent.error(audio());

      expect(screen.getByText('여기서 들을 수 없는 파일이에요')).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: '재생' })).not.toBeInTheDocument();
      expect(screen.getByRole('button', { name: '폴더에서 보기' })).toBeInTheDocument();
    });

    it('파일을 읽지 못해도 같다', async () => {
      desktop.hasRecording.mockResolvedValue(true);
      desktop.readRecording.mockResolvedValue(null);

      await show({ recordings: [AT_SEAT1] });

      expect(screen.getByText('여기서 들을 수 없는 파일이에요')).toBeInTheDocument();
    });
  });
});
