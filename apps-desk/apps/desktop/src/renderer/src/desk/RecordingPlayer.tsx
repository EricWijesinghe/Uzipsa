import { Button, formatDuration, IconButton, t } from '@desk/ui';
import { useEffect, useRef, useState } from 'react';

import type { KeyboardEvent, MouseEvent, ReactElement } from 'react';

export interface RecordingPlayerProps {
  // 이 PC 의 녹취 폴더에 있는 파일의 이름.
  readonly fileName: string;
  // 녹음의 길이(초)를 알게 되면 알린다. 제목 옆에 적는다.
  readonly onDuration?: (seconds: number) => void;
}

const SPEEDS = [1, 1.5, 2] as const;
// 화살표 키로 옮기는 폭(초).
const SEEK_STEP = 5;

function clock(seconds: number): string {
  const whole = Math.max(0, Math.floor(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, '0')}`;
}

function mimeOf(fileName: string): string {
  return fileName.toLowerCase().endsWith('.mp3') ? 'audio/mpeg' : 'audio/wav';
}

// 녹음 파일을 읽어 화면 안에서만 쓰는 주소로 만든다. 파일은 이 PC 밖으로 나가지 않는다.
// null 은 읽는 중, false 는 읽지 못한 것이다.
function useRecordingUrl(fileName: string): string | false | null {
  const [url, setUrl] = useState<string | false | null>(null);

  useEffect(() => {
    let active = true;
    let created: string | null = null;
    void window.desktop.readRecording(fileName).then(
      (bytes) => {
        if (!active) {
          return;
        }
        if (bytes === null) {
          setUrl(false);
          return;
        }
        // 받은 조각을 새 버퍼에 옮겨 담는다 — 통로를 건너온 것은 다른 곳과 나눠 쓰는 버퍼일 수 있다.
        created = URL.createObjectURL(
          new Blob([new Uint8Array(bytes)], { type: mimeOf(fileName) }),
        );
        setUrl(created);
      },
      () => {
        if (active) {
          setUrl(false);
        }
      },
    );
    return () => {
      active = false;
      if (created !== null) {
        URL.revokeObjectURL(created);
      }
    };
  }, [fileName]);

  return url;
}

// 이 PC 에 있는 녹취를 듣는다: 재생 · 멈춤, 위치 옮기기, 빠르기, 폴더에서 보기.
export function RecordingPlayer({ fileName, onDuration }: RecordingPlayerProps): ReactElement {
  const url = useRecordingUrl(fileName);
  const audioRef = useRef<HTMLAudioElement>(null);
  const [duration, setDuration] = useState(0);
  const [position, setPosition] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState(0);
  // 파일은 있는데 프로그램이 틀 수 없는 소리 형식이다.
  const [broken, setBroken] = useState(false);

  const showInFolder = (
    <IconButton
      icon="folder"
      label={t('폴더에서 보기')}
      onClick={() => {
        window.desktop.openRecordingFolder(fileName);
      }}
    />
  );

  if (url === false || broken) {
    return (
      <div className="rec-player rec-player--broken">
        <span className="rec-player__note">{t('여기서 들을 수 없는 파일이에요')}</span>
        {showInFolder}
      </div>
    );
  }

  const seek = (seconds: number): void => {
    const audio = audioRef.current;
    if (audio !== null && duration > 0) {
      audio.currentTime = Math.max(0, Math.min(duration, seconds));
      setPosition(audio.currentTime);
    }
  };
  const toggle = (): void => {
    const audio = audioRef.current;
    if (audio === null) {
      return;
    }
    if (audio.paused) {
      void audio.play().catch(() => {
        setBroken(true);
      });
    } else {
      audio.pause();
    }
  };
  const onBarClick = (event: MouseEvent<HTMLDivElement>): void => {
    const box = event.currentTarget.getBoundingClientRect();
    if (box.width > 0) {
      seek(((event.clientX - box.left) / box.width) * duration);
    }
  };
  const onBarKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    if (event.key === 'ArrowRight' || event.key === 'ArrowLeft') {
      event.preventDefault();
      seek(position + (event.key === 'ArrowRight' ? SEEK_STEP : -SEEK_STEP));
    }
    if (event.key === ' ') {
      event.preventDefault();
      toggle();
    }
  };
  const nextSpeed = (): void => {
    const next = (speed + 1) % SPEEDS.length;
    setSpeed(next);
    if (audioRef.current !== null) {
      audioRef.current.playbackRate = SPEEDS[next] ?? 1;
    }
  };

  return (
    <div className="rec-player">
      {url !== null && (
        // 통화 녹음이라 자막이 없다.
        // eslint-disable-next-line jsx-a11y/media-has-caption -- 사람의 통화를 그대로 녹음한 것이라 자막 파일이 없다
        <audio
          ref={audioRef}
          src={url}
          preload="metadata"
          onLoadedMetadata={(event) => {
            const total = event.currentTarget.duration;
            const seconds = Number.isFinite(total) ? total : 0;
            setDuration(seconds);
            onDuration?.(seconds);
          }}
          onTimeUpdate={(event) => {
            setPosition(event.currentTarget.currentTime);
          }}
          onPlay={() => {
            setPlaying(true);
          }}
          onPause={() => {
            setPlaying(false);
          }}
          onEnded={() => {
            setPlaying(false);
          }}
          onError={() => {
            setBroken(true);
          }}
        />
      )}
      <IconButton
        className="rec-player__play"
        icon={playing ? 'pause' : 'play'}
        label={playing ? t('멈춤') : t('재생')}
        disabled={url === null}
        onClick={toggle}
      />
      <div
        className="rec-player__bar"
        role="slider"
        tabIndex={0}
        aria-label={t('재생 위치')}
        aria-valuemin={0}
        aria-valuemax={Math.floor(duration)}
        aria-valuenow={Math.floor(position)}
        aria-valuetext={`${clock(position)} / ${formatDuration(Math.floor(duration))}`}
        onClick={onBarClick}
        onKeyDown={onBarKeyDown}
      >
        <i style={{ width: `${duration > 0 ? (position / duration) * 100 : 0}%` }} />
      </div>
      <span className="rec-player__time num">{clock(position)}</span>
      <Button className="rec-player__speed" size="s" variant="subtle" onClick={nextSpeed}>
        {t('{0}배', SPEEDS[speed] ?? '')}
      </Button>
      {showInFolder}
    </div>
  );
}
