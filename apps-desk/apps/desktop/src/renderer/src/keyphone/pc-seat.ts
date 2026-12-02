const STORAGE_KEY = 'counselor.keyphone.pc-seat';

// 이 PC 의 키폰. 프로그램은 책상에 놓인 키폰이 어느 번호인지 알아낼 수 없다. 그래서 이 PC 에서 처음 로그인한 사람의
// 배정 번호를 기억해 두고, 배정 번호가 다른 사람이 로그인하면 알려 준다 — 알림창은 로그인한 사람의 번호를 따라가므로,
// 남의 자리에 앉으면 눈앞의 전화가 울려도 화면에는 아무것도 뜨지 않는다.
export interface PcSeat {
  readonly label: string;
  readonly number070: string;
}

function isSeat(value: unknown): value is PcSeat {
  return (
    typeof value === 'object' &&
    value !== null &&
    'label' in value &&
    typeof value.label === 'string' &&
    'number070' in value &&
    typeof value.number070 === 'string' &&
    value.number070 !== ''
  );
}

export function readPcSeat(): PcSeat | null {
  try {
    const value: unknown = JSON.parse(window.localStorage.getItem(STORAGE_KEY) ?? 'null');
    return isSeat(value) ? { label: value.label, number070: value.number070 } : null;
  } catch {
    // 읽을 수 없는 값이면 기억해 둔 것이 없는 것으로 본다.
    return null;
  }
}

export function storePcSeat(seat: PcSeat): void {
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(seat));
  } catch {
    // 저장이 막혀도 프로그램은 쓴다. 다음에 켤 때 다시 기억할 뿐이다.
  }
}

// 이 PC 의 키폰을 기억해 두는 곳.
export interface PcSeatMemory {
  readonly read: () => PcSeat | null;
  readonly store: (seat: PcSeat) => void;
}

// 처음 쓰는 PC 면 이 사람의 번호를 이 PC 의 키폰으로 기억한다. 같은 번호면 표시 이름만 새로 적는다.
// 다른 번호면 기억해 둔 것을 그대로 둔다 — 남의 자리에 한 번 앉았다고 PC 의 키폰이 바뀌면 안 된다.
export function recallPcSeat(memory: PcSeatMemory, mine: PcSeat): PcSeat {
  const remembered = memory.read();
  if (remembered !== null && remembered.number070 !== mine.number070) {
    return remembered;
  }
  memory.store(mine);
  return mine;
}

export function sameSeat(one: PcSeat, other: PcSeat): boolean {
  return one.number070 === other.number070;
}
