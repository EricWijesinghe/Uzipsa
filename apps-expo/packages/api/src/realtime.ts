// Live updates over the server's WebSocket (expo-port 01 §7): `POST /realtime/ticket` -> `wss://<host>/v1/ws?ticket=`.
// Frames are JSON `{type, data}`. Every drop, and every reconnect after one, emits `{type:'resync'}` so screens reload
// whatever they may have missed.

import type { Api } from './client';
import { call } from './http';
import type { RealtimeEvent } from './v1';

/** The part of `WebSocket` this class uses (the browser's and React Native's both fit). */
export interface SocketLike {
  onopen: (() => void) | null;
  onmessage: ((e: { data: unknown }) => void) | null;
  onclose: (() => void) | null;
  onerror: (() => void) | null;
  close(): void;
}

export interface RealtimeOptions {
  socket?: (url: string) => SocketLike;
  random?: () => number;
  setTimer?: (fn: () => void, ms: number) => unknown;
  clearTimer?: (handle: unknown) => void;
}

const MAX_BACKOFF_S = 30;

/** Seconds before reconnect attempt `n` (0-based): min(30, 2^n) plus up to one second of jitter. */
export const backoffSeconds = (attempt: number, random: () => number = Math.random) =>
  Math.min(MAX_BACKOFF_S, 2 ** attempt) + random();

/** `https://host` -> `wss://host/v1/ws?ticket=…` (`http` -> `ws` for a local server). */
export const socketUrl = (baseUrl: string, ticket: string) =>
  `${baseUrl.replace(/^http/, 'ws')}/v1/ws?ticket=${encodeURIComponent(ticket)}`;

export class Realtime {
  private readonly listeners = new Set<(e: RealtimeEvent) => void>();
  private socket: SocketLike | null = null;
  private timer: unknown = null;
  private attempt = 0;
  private gen = 0;
  private wanted = false;
  private readonly open: (url: string) => SocketLike;
  private readonly random: () => number;
  private readonly setTimer: (fn: () => void, ms: number) => unknown;
  private readonly clearTimer: (handle: unknown) => void;

  constructor(
    private readonly api: Api,
    opts: RealtimeOptions = {},
  ) {
    this.open = opts.socket ?? ((url) => new WebSocket(url) as unknown as SocketLike);
    this.random = opts.random ?? Math.random;
    this.setTimer = opts.setTimer ?? ((fn, ms) => setTimeout(fn, ms));
    this.clearTimer = opts.clearTimer ?? ((h) => clearTimeout(h as ReturnType<typeof setTimeout>));
  }

  subscribe(listener: (e: RealtimeEvent) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Starts (member start, console sign-in). Does nothing while already connected or connecting. */
  connect(): void {
    if (this.wanted) return;
    this.wanted = true;
    void this.dial();
  }

  /** Stops for good (sign-out). Pending tickets and timers are dropped. */
  disconnect(): void {
    this.wanted = false;
    this.drop();
  }

  /** App back in the foreground or the subject changed: fresh connection, backoff reset, and a resync. */
  reconnect(): void {
    this.drop();
    this.attempt = 0;
    this.wanted = true;
    this.emit({ type: 'resync' });
    void this.dial();
  }

  private drop() {
    this.gen += 1;
    if (this.timer !== null) this.clearTimer(this.timer);
    this.timer = null;
    const s = this.socket;
    this.socket = null;
    if (s) {
      s.onclose = null;
      s.close();
    }
  }

  private emit(e: RealtimeEvent) {
    this.listeners.forEach((l) => l(e));
  }

  private async dial(): Promise<void> {
    const gen = ++this.gen;
    let ticket: string;
    try {
      const r = await call<{ ticket?: unknown }>(this.api, 'POST', '/v1/realtime/ticket');
      if (typeof r?.ticket !== 'string') throw new Error('no ticket');
      ticket = r.ticket;
    } catch {
      if (gen === this.gen) this.retry();
      return;
    }
    // A sign-out or a newer connect happened while the ticket was on its way: this one is stale.
    if (gen !== this.gen || !this.wanted) return;
    const s = this.open(socketUrl(this.api.baseUrl, ticket));
    this.socket = s;
    s.onopen = () => {
      if (this.attempt > 0) this.emit({ type: 'resync' });
      this.attempt = 0;
    };
    s.onmessage = (e) => {
      try {
        const frame = JSON.parse(String(e.data)) as RealtimeEvent;
        if (typeof frame?.type === 'string') this.emit(frame);
      } catch {
        // not JSON: ignore the frame, the connection stays
      }
    };
    s.onerror = () => s.close();
    s.onclose = () => {
      if (this.socket !== s) return;
      this.socket = null;
      this.emit({ type: 'resync' });
      this.retry();
    };
  }

  private retry() {
    // Signed out: nothing to reconnect to until the next sign-in calls connect().
    if (!this.wanted || !this.api.session.snapshot().signedIn) {
      this.wanted = false;
      return;
    }
    const gen = this.gen;
    const ms = backoffSeconds(this.attempt, this.random) * 1000;
    this.attempt += 1;
    this.timer = this.setTimer(() => {
      this.timer = null;
      if (gen === this.gen && this.wanted) void this.dial();
    }, ms);
  }
}
