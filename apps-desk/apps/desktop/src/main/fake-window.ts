type Listener = (...args: unknown[]) => void;

// 테스트에서 Electron 의 창을 흉내 낸다. 무엇으로 만들었고 무엇을 불렀는지만 적어 둔다.
export class FakeWindow {
  static last: FakeWindow | null = null;
  readonly options: Record<string, unknown>;
  readonly listeners = new Map<string, Listener[]>();
  readonly calls: string[] = [];
  minimized = false;
  maximized = false;
  visible = false;
  bounds = { x: 40, y: 50, width: 1200, height: 800 };
  openHandler: (() => unknown) | null = null;
  // 화면에 보낸 메시지.
  readonly sent: { readonly channel: string; readonly value: unknown }[] = [];
  readonly webContents = {
    id: FakeWindow.nextId(),
    setWindowOpenHandler: (handler: () => unknown): void => {
      this.openHandler = handler;
    },
    on: (event: string, listener: Listener): void => {
      this.on(`webContents:${event}`, listener);
    },
    send: (channel: string, value: unknown): void => {
      this.sent.push({ channel, value });
    },
    reload: (): void => {
      this.calls.push('reload');
    },
  };
  private static count = 0;

  private static nextId(): number {
    FakeWindow.count += 1;
    return FakeWindow.count;
  }

  constructor(options: Record<string, unknown>) {
    this.options = options;
    FakeWindow.last = this;
  }

  on(event: string, listener: Listener): void {
    this.listeners.set(event, [...(this.listeners.get(event) ?? []), listener]);
  }
  once(event: string, listener: Listener): void {
    this.on(event, listener);
  }
  emit(event: string, ...args: unknown[]): void {
    for (const listener of this.listeners.get(event) ?? []) {
      listener(...args);
    }
  }
  isMinimized(): boolean {
    return this.minimized;
  }
  isMaximized(): boolean {
    return this.maximized;
  }
  getNormalBounds(): typeof this.bounds {
    return this.bounds;
  }
  restore(): void {
    this.calls.push('restore');
  }
  show(): void {
    this.visible = true;
    this.calls.push('show');
  }
  showInactive(): void {
    this.visible = true;
    this.calls.push('showInactive');
  }
  focus(): void {
    this.calls.push('focus');
  }
  hide(): void {
    this.visible = false;
    this.calls.push('hide');
  }
  getBounds(): typeof this.bounds {
    return this.bounds;
  }
  setBounds(bounds: typeof this.bounds): void {
    this.bounds = bounds;
    this.calls.push(`bounds ${bounds.x},${bounds.y} ${bounds.width}x${bounds.height}`);
  }
  setIgnoreMouseEvents(ignore: boolean, options?: { readonly forward?: boolean }): void {
    this.calls.push(`ignore-mouse ${String(ignore)} forward=${String(options?.forward ?? false)}`);
  }
  maximize(): void {
    this.calls.push('maximize');
  }
  unmaximize(): void {
    this.calls.push('unmaximize');
  }
  isVisible(): boolean {
    return this.visible;
  }
  setResizable(resizable: boolean): void {
    this.calls.push(`resizable ${String(resizable)}`);
  }
  setMaximizable(maximizable: boolean): void {
    this.calls.push(`maximizable ${String(maximizable)}`);
  }
  setMinimumSize(width: number, height: number): void {
    this.calls.push(`min ${width}x${height}`);
  }
  setSize(width: number, height: number): void {
    this.calls.push(`size ${width}x${height}`);
  }
  setPosition(x: number, y: number): void {
    this.calls.push(`position ${x},${y}`);
  }
  center(): void {
    this.calls.push('center');
  }
  setBackgroundColor(color: string): void {
    this.calls.push(`background ${color}`);
  }
  setTitleBarOverlay(overlay: Record<string, unknown>): void {
    this.calls.push(`overlay ${JSON.stringify(overlay)}`);
  }
  async loadURL(url: string): Promise<void> {
    this.calls.push(`load ${url}`);
    return Promise.resolve();
  }
}

export const WORK_AREA = { x: 0, y: 0, width: 1920, height: 1032 };

const screenListeners = new Map<string, (() => void)[]>();

export const fakeScreen = {
  // 주 모니터의 작업 영역. 해상도가 바뀌는 상황을 흉내 낼 때 바꾼다.
  workArea: WORK_AREA,
  getAllDisplays: (): readonly { readonly workArea: typeof WORK_AREA }[] => [
    { workArea: fakeScreen.workArea },
  ],
  getPrimaryDisplay: (): { readonly workArea: typeof WORK_AREA } => ({
    workArea: fakeScreen.workArea,
  }),
  on: (event: string, listener: () => void): void => {
    screenListeners.set(event, [...(screenListeners.get(event) ?? []), listener]);
  },
  emit: (event: string): void => {
    for (const listener of screenListeners.get(event) ?? []) {
      listener();
    }
  },
  reset: (): void => {
    fakeScreen.workArea = WORK_AREA;
    screenListeners.clear();
  },
};
