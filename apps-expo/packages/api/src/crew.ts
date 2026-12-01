// Worker pool calls for the team app (M3.3, feature.team_app): a team leader's crew and asks for workers; a pool
// worker's offered days, accept or reject, and days off. The server checks every call and answers 404 while off.

import type { Api } from './client';
import { call } from './http';

export type CrewDayStatus = 'pending' | 'accepted' | 'rejected' | 'auto_accepted';

/** A worker given to the leader for one day; `phone` is null once the worker rejected it. */
export interface CrewDay {
  id: number;
  date: string;
  member_id: string;
  name: string;
  phone: string | null;
  status: CrewDayStatus;
  reject_reason: string | null;
  /** That day's pay (the leader pays the crew); null while no base wage was set. */
  wage: number | null;
}
export interface CrewAsk {
  id: number;
  date: string;
  member_id: string | null;
  name: string | null;
  headcount: number;
  note: string | null;
  status: 'open' | 'approved' | 'declined' | 'cancelled';
}
/** One of the worker's own days, with the leader to call. */
export interface WorkerDay {
  id: number;
  date: string;
  leader_name: string;
  team_name: string;
  leader_phone: string | null;
  status: CrewDayStatus;
  reject_reason: string | null;
  wage: number | null;
}

export const myCrew = (api: Api, from: string, to: string) =>
  call<{ days: CrewDay[]; requests: CrewAsk[] }>(api, 'GET', '/v1/team/crew', { query: { from, to } });
/** Pool workers free that day (names only), to propose one. */
export const freeWorkers = (api: Api, date: string) =>
  call<{ date: string; workers: { id: string; name: string }[] }>(api, 'GET', '/v1/team/crew/available', {
    query: { date },
  });
/** Without `memberId`: any `headcount` workers; with it, a proposal of that worker. The office answers. */
export const askForWorkers = (api: Api, date: string, opts: { memberId?: string; headcount?: number; note?: string }) =>
  call<{ id: number; status: 'open' }>(api, 'POST', '/v1/team/crew/requests', {
    body: { date, member_id: opts.memberId, headcount: opts.headcount, note: opts.note },
  });
export const cancelAsk = (api: Api, askId: number) => call(api, 'POST', `/v1/team/crew/requests/${askId}/cancel`);
/** Frees the worker from one of the leader's coming days. */
export const releaseCrewDay = (api: Api, dayId: number) => call(api, 'DELETE', `/v1/team/crew/days/${dayId}`);

export const myWorkDays = (api: Api, from: string, to: string) =>
  call<{ days: WorkerDay[]; days_off: string[] }>(api, 'GET', '/v1/team/worker/days', { query: { from, to } });
/** 409 `day_decided` once answered (or accepted at 23:00 the evening before). */
export const answerWorkDay = (api: Api, dayId: number, accept: boolean, reason?: string) =>
  call<{ status: CrewDayStatus }>(api, 'POST', `/v1/team/worker/days/${dayId}/${accept ? 'accept' : 'reject'}`, {
    body: accept ? {} : { reason },
  });
/** From tomorrow on; 409 `day_offered` while a day with a leader stands that date. */
export const setDayOff = (api: Api, date: string, off: boolean) =>
  call(api, 'PUT', '/v1/team/worker/days-off', { body: { date, off } });
