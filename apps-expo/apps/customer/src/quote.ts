// Questions of the 입주/이사/집 전체 estimate (Flutter quote_flow.dart, QuoteAnswers), sent as `answers`.

import type { MessageKey } from '@uzipsa/i18n';

export type Home = 'one_two_room' | 'apartment' | 'villa_house';
export const HOMES: readonly Home[] = ['one_two_room', 'apartment', 'villa_house'];
export const HOME_KEYS: Record<Home, MessageKey> = {
  one_two_room: 'hgHomeOneTwo',
  apartment: 'hgHomeApartment',
  villa_house: 'hgHomeVilla',
};
export const isHome = (v: unknown): v is Home => HOMES.includes(v as Home);

export interface Answers {
  cleaning_type: string | null;
  luggage: string;
  building: string | null;
  home_type: Home | null;
  layout: string | null;
  duplex: boolean | null;
  bathrooms: number;
  balconies: number;
  elevator: boolean | null;
  floor_3_or_higher: boolean;
}

export type Step = 'type' | 'basic' | 'space' | 'estimate';

export const MAX_ROOM_COUNT = 5;
export const LUGGAGE = ['empty', 'not_unpacked', 'partly_unpacked'] as const;

/** Luggage answers each service offers (c07m1, c07h1, c07j1). */
export function luggageFor(service: string): readonly string[] {
  if (service === 'move_out') return ['empty', 'partly_unpacked', 'fully_lived_in', 'unknown'];
  if (service === 'whole_home') return ['fully_lived_in', 'partly_unpacked', 'unknown'];
  return LUGGAGE;
}
const ALL_LAYOUTS = ['studio', 'one_and_half', 'two_rooms', 'three_rooms', 'four_plus'];

/** Layout names as c07m2 draws them: 원룸, 1.5룸, 방 2개, 방 3개, 방 4개 이상. */
export const LAYOUT_KEYS: Record<string, MessageKey> = {
  studio: 'layout_studio',
  one_and_half: 'layout_one_and_half',
  two_rooms: 'layout_two_rooms',
  three_rooms: 'layout_three_rooms',
  four_plus: 'layout_four_plus',
};
export const TYPE_KEYS: Record<string, MessageKey> = {
  standard: 'type_standard',
  same_day_move: 'type_same_day_move',
  some_luggage_left: 'type_some_luggage_left',
  normal_move_in: 'type_normal_move_in',
  after_interior: 'type_after_interior',
  lived_in_deep_clean: 'type_lived_in_deep_clean',
};

/** 퇴거 청소 words its luggage options its own way (design p14, c07h1); 짐 없음 reads the same. */
export const luggageKey = (code: string, moveOut: boolean): MessageKey =>
  (moveOut && code !== 'empty' ? `luggage_out_${code}` : `luggage_${code}`) as MessageKey;

export const cleaningTypes = (service: string) =>
  service === 'move_in' ? ['normal_move_in', 'after_interior'] : ['standard', 'same_day_move', 'some_luggage_left'];

/** Layouts a home offers: 원룸·투룸 has no 3+ rooms, 아파트 no studio. */
export function layoutsFor(home: Home | null): string[] {
  if (home === 'one_two_room') return ['studio', 'one_and_half', 'two_rooms'];
  if (home === 'apartment') return ['two_rooms', 'three_rooms', 'four_plus'];
  return ALL_LAYOUTS;
}

/** Three question pages, then the estimate (c07m1–m4); whole-home's first page asks the luggage only (c07j1). */
export const QUOTE_STEPS: readonly Step[] = ['type', 'basic', 'space', 'estimate'];
export const QUESTION_PAGES = 3;

/** The services the move questions (cleaning kind, how full the home is) belong to. */
const MOVE_QUOTES = new Set(['move_in', 'move_out', 'whole_home']);
export const asksMoveType = (service: string) => MOVE_QUOTES.has(service);

/** The pages of `service`'s estimate: any other quote service (window, ...) skips the move questions. */
export const quoteSteps = (service: string): readonly Step[] =>
  asksMoveType(service) ? QUOTE_STEPS : QUOTE_STEPS.filter((s) => s !== 'type');

/**
 * Start answers: the home picked on the older chooser answers 건물 유형, else it is filed as 기타 (Version 1 asks seven
 * questions and the building type is not one of them); whole-home is a lived-in deep clean.
 */
export function initialAnswers(service: string, home: Home | null): Answers {
  const wholeHome = service === 'whole_home';
  return {
    cleaning_type: wholeHome ? 'lived_in_deep_clean' : asksMoveType(service) ? null : 'standard',
    luggage: wholeHome ? 'fully_lived_in' : 'empty',
    building: home === 'apartment' ? 'apartment' : home === 'villa_house' ? 'villa' : 'other',
    home_type: home,
    layout: null,
    duplex: null,
    bathrooms: 1,
    balconies: 0,
    elevator: null,
    floor_3_or_higher: false,
  };
}

export function stepDone(step: Step, a: Answers): boolean {
  if (step === 'type') return a.cleaning_type !== null;
  if (step === 'basic') return a.layout !== null && a.duplex !== null;
  if (step === 'space') return a.elevator !== null;
  return true;
}

/** `answers` of the request and of `POST /quote/estimate`; aircon add-ons are not offered in Version 1. */
export const answersBody = (a: Answers) => ({ ...a, ac_addons: [] as unknown[] });

/** Service a 신축 / 구축 answer opens: the group's `build_age` mapping, else the built-in codes. */
export function buildAgeService(config: Record<string, unknown> | undefined, isNew: boolean): string {
  const ages = config?.build_age as Record<string, unknown> | undefined;
  const code = ages?.[isNew ? 'new' : 'old'];
  return typeof code === 'string' && code !== '' ? code : isNew ? 'move_in' : 'move_out';
}

/** Homes a move group offers (`config.home_types`), all three when it names none. */
export function homesFor(config: Record<string, unknown> | undefined): Home[] {
  const codes = config?.home_types;
  const homes = Array.isArray(codes) ? codes.filter(isHome) : [];
  return homes.length > 0 ? homes : [...HOMES];
}

/** `total` of an estimate answer, or null when it has none. */
export const estimateTotal = (e: unknown): number | null => {
  const total = (e as { total?: unknown } | null)?.total;
  return typeof total === 'number' && Number.isFinite(total) ? total : null;
};
