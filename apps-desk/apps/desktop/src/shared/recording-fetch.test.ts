import { describe, expect, it } from 'vitest';

import { isRecordingFetchState, sameRecordingFetchState } from './recording-fetch';
import { isAudioHead } from './recordings';

describe('녹음 파일 받기의 상태', () => {
  it('정해 둔 상태만 받는다', () => {
    for (const phase of ['idle', 'signingIn', 'needsCaptcha', 'ready']) {
      expect(isRecordingFetchState({ phase })).toBe(true);
    }
    for (const reason of ['rejected', 'unreachable', 'unreadable']) {
      expect(isRecordingFetchState({ phase: 'failed', reason })).toBe(true);
    }
  });

  it('모르는 상태 · 까닭 없는 실패 · 모르는 까닭은 받지 않는다', () => {
    for (const value of [
      null,
      'ready',
      {},
      { phase: 'done' },
      { phase: 'failed' },
      { phase: 'failed', reason: 'tired' },
    ]) {
      expect(isRecordingFetchState(value)).toBe(false);
    }
  });

  it('같은 상태인지는 단계와, 실패라면 까닭으로 본다', () => {
    expect(sameRecordingFetchState({ phase: 'ready' }, { phase: 'ready' })).toBe(true);
    expect(sameRecordingFetchState({ phase: 'ready' }, { phase: 'idle' })).toBe(false);
    expect(
      sameRecordingFetchState(
        { phase: 'failed', reason: 'rejected' },
        { phase: 'failed', reason: 'unreachable' },
      ),
    ).toBe(false);
    expect(
      sameRecordingFetchState(
        { phase: 'failed', reason: 'rejected' },
        { phase: 'failed', reason: 'rejected' },
      ),
    ).toBe(true);
  });
});

describe('소리 파일의 앞머리', () => {
  function bytes(text: string): Uint8Array {
    return Uint8Array.from(text, (char) => char.charCodeAt(0));
  }

  it('wav 와 mp3 를 알아본다', () => {
    expect(isAudioHead(bytes('RIFF....WAVEfmt '))).toBe(true);
    expect(isAudioHead(bytes('ID3...'))).toBe(true);
    expect(isAudioHead(Uint8Array.of(0xff, 0xfb, 0x90, 0x00))).toBe(true);
  });

  it('안내 페이지 · 빈 파일은 소리 파일이 아니다', () => {
    expect(isAudioHead(bytes('<html><script>alert("x")</script>'))).toBe(false);
    expect(isAudioHead(bytes('<script>history.back()</script>'))).toBe(false);
    expect(isAudioHead(new Uint8Array())).toBe(false);
  });
});
