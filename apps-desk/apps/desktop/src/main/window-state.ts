export interface Area {
  readonly x: number;
  readonly y: number;
  readonly width: number;
  readonly height: number;
}

export interface WindowState {
  // 위치가 없으면 화면 가운데에 띄운다.
  readonly x?: number;
  readonly y?: number;
  readonly width: number;
  readonly height: number;
  readonly maximized: boolean;
}

export const MIN_WIDTH = 640;
export const MIN_HEIGHT = 480;

const DEFAULT_WIDTH = 1440;
const DEFAULT_HEIGHT = 900;
// 처음 띄울 때 화면 가장자리에 두는 여유.
const DEFAULT_MARGIN_X = 80;
const DEFAULT_MARGIN_Y = 48;
// 제목 표시줄이 이만큼은 화면 안에 있어야 창을 잡아끌 수 있다.
const VISIBLE_WIDTH = 120;
const VISIBLE_HEIGHT = 40;

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), Math.max(min, max));
}

export function defaultWindowState(workArea: Area): WindowState {
  return {
    width: clamp(DEFAULT_WIDTH, MIN_WIDTH, workArea.width - DEFAULT_MARGIN_X),
    height: clamp(DEFAULT_HEIGHT, MIN_HEIGHT, workArea.height - DEFAULT_MARGIN_Y),
    maximized: false,
  };
}

function finiteNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? Math.round(value) : null;
}

function readSaved(saved: unknown): {
  readonly x: number | null;
  readonly y: number | null;
  readonly width: number;
  readonly height: number;
  readonly maximized: boolean;
} | null {
  if (typeof saved !== 'object' || saved === null) {
    return null;
  }
  const record: Readonly<Record<string, unknown>> = { ...saved };
  const width = finiteNumber(record['width']);
  const height = finiteNumber(record['height']);
  if (width === null || height === null) {
    return null;
  }
  return {
    x: finiteNumber(record['x']),
    y: finiteNumber(record['y']),
    width,
    height,
    maximized: record['maximized'] === true,
  };
}

// 창의 윗부분(제목 표시줄)이 이 화면에 걸쳐 있는가.
function reachableOn(area: Area, x: number, y: number, width: number): boolean {
  const overlap = Math.min(x + width, area.x + area.width) - Math.max(x, area.x);
  return overlap >= VISIBLE_WIDTH && y >= area.y && y <= area.y + area.height - VISIBLE_HEIGHT;
}

// 저장해 둔 창 위치 · 크기를 지금 연결된 화면에 맞게 고쳐 돌려준다.
// 모니터를 뺐거나 해상도를 바꿔 창이 화면 밖에 있게 됐으면 크기만 살리고 가운데로 옮긴다.
export function restoreWindowState(
  saved: unknown,
  workAreas: readonly Area[],
  primary: Area,
): WindowState {
  const read = readSaved(saved);
  if (read === null) {
    return defaultWindowState(primary);
  }
  const { x, y, maximized } = read;
  const home =
    x === null || y === null
      ? undefined
      : workAreas.find((area) => reachableOn(area, x, y, read.width));
  const area = home ?? primary;
  const size = {
    width: clamp(read.width, MIN_WIDTH, area.width),
    height: clamp(read.height, MIN_HEIGHT, area.height),
    maximized,
  };
  return home === undefined || x === null || y === null ? size : { ...size, x, y };
}
