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

export type Step = 'type' | 'basic' | 'space';

export const MAX_ROOM_COUNT = 5;
export const LUGGAGE = ['empty', 'not_unpacked', 'partly_unpacked'] as const;
export const BUILDINGS = ['apartment', 'officetel', 'villa', 'commercial'] as const;
const ALL_LAYOUTS = ['studio', 'one_and_half', 'two_rooms', 'three_rooms', 'four_plus'];

export const BUILDING_KEYS: Record<string, MessageKey> = {
  apartment: 'building_apartment',
  officetel: 'building_officetel',
  villa: 'dfBldVillaHouse',
  commercial: 'building_commercial',
};
export const LAYOUT_KEYS: Record<string, MessageKey> = {
  studio: 'layout_studio',
  one_and_half: 'dfLayoutOneHalf',
  two_rooms: 'dfLayoutTwo',
  three_rooms: 'dfLayoutThree',
  four_plus: 'dfLayoutFour',
};
export const TYPE_KEYS: Record<string, MessageKey> = {
  standard: 'type_standard',
  same_day_move: 'type_same_day_move',
  some_luggage_left: 'type_some_luggage_left',
  normal_move_in: 'type_normal_move_in',
  after_interior: 'type_after_interior',
};

/** 퇴거 청소 words its luggage options its own way (design p14). */
export const luggageKey = (code: string, moveOut: boolean): MessageKey =>
  (moveOut && code === 'partly_unpacked' ? 'luggage_out_partly_unpacked' : `luggage_${code}`) as MessageKey;

export const cleaningTypes = (service: string) =>
  service === 'move_in' ? ['normal_move_in', 'after_interior'] : ['standard', 'same_day_move', 'some_luggage_left'];

/** Layouts a home offers: 원룸·투룸 has no 3+ rooms, 아파트 no studio. */
export function layoutsFor(home: Home | null): string[] {
  if (home === 'one_two_room') return ['studio', 'one_and_half', 'two_rooms'];
  if (home === 'apartment') return ['two_rooms', 'three_rooms', 'four_plus'];
  return ALL_LAYOUTS;
}

/** Whole-home skips the cleaning-type page. */
export const stepsFor = (service: string): Step[] =>
  service === 'whole_home' ? ['basic', 'space'] : ['type', 'basic', 'space'];

/** Start answers: the home picked before the flow answers 건물 유형; whole-home is a lived-in deep clean. */
export function initialAnswers(service: string, home: Home | null): Answers {
  const wholeHome = service === 'whole_home';
  return {
    cleaning_type: wholeHome ? 'lived_in_deep_clean' : null,
    luggage: wholeHome ? 'fully_lived_in' : 'empty',
    building: home === 'apartment' ? 'apartment' : home === 'villa_house' ? 'villa' : home ? 'other' : null,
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
  if (step === 'basic') return a.building !== null && a.layout !== null && a.duplex !== null;
  return a.elevator !== null;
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
