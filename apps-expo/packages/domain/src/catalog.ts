// Catalogue shapes as the API sends them (GET /v1/services, GET /v1/service-groups) and the counts price rules.
// Mirrors the server's counts rules (domain money.rs, pricing): keep both in step.

export type PricingType = 'fixed' | 'unit' | 'quote' | 'counts';

export interface UnitOption {
  label_key: string;
  minutes: number;
  price: number;
}

export interface Pricing {
  type: PricingType;
  price?: number | null;
  minutes?: number | null;
  units?: UnitOption[];
  max_each?: number | null;
  multi_discount_bps?: number | null;
}

export interface Service {
  code: string;
  pricing: Pricing;
  needs_preparation?: boolean;
  max_pyeong?: number | null;
  /** `icon`: a bundled art key or the public link of the office's own picture, set in the console. */
  content?: { image_url?: string; icon?: string } & Record<string, unknown>;
}

export interface ServiceGroup {
  code: string;
  /** `{ko, en}` */
  title: Record<string, string>;
  sort_order?: number;
  active?: boolean;
  /** `move` (home type questions first), `list` (picker of services) or `direct` (one service). */
  chooser: string;
  icon: string;
  /** null, "N" or "HOT", derived by the server from member services. */
  badge?: string | null;
  services: string[];
  config?: Record<string, unknown>;
}

export const MIN_COUNT_MINUTES = 60;
export const MAX_COUNT = 20;
const BASIS_POINTS = 10_000;

const timesBps = (won: number, bps: number) => Math.floor((won * bps + BASIS_POINTS / 2) / BASIS_POINTS);
const round100 = (won: number) => Math.floor((won + 50) / 100) * 100;

function countsSum(s: Service, counts: readonly number[], field: (u: UnitOption) => number): number {
  return (s.pricing.units ?? []).reduce((sum, u, i) => sum + field(u) * (counts[i] ?? 0), 0);
}

/** Sum of `price × count` with the multi-item discount applied once two or more items are picked. */
export function countsPrice(s: Service, counts: readonly number[]): number {
  const gross = countsSum(s, counts, (u) => u.price);
  const items = counts.reduce((a, b) => a + b, 0);
  const bps = s.pricing.multi_discount_bps ?? 0;
  if (items < 2 || bps === 0) return gross;
  return gross - round100(timesBps(gross, bps));
}

/** Sum of `minutes × count`, at least an hour whenever anything is picked. */
export function countsMinutes(s: Service, counts: readonly number[]): number {
  const sum = countsSum(s, counts, (u) => u.minutes);
  return sum === 0 ? 0 : Math.max(sum, MIN_COUNT_MINUTES);
}

/** False for quote services: they have no fixed price to pay online, so the customer catalogue leaves them out. */
export const isListed = (s: Service) => s.pricing.type !== 'quote';

/** The icon id a service shows: the one set in the console, else its bundled `svc_<code>` art. */
export const serviceIcon = (s: Pick<Service, 'code' | 'content'>) => {
  const icon = s.content?.icon;
  return typeof icon === 'string' && icon !== '' ? icon : `svc_${s.code}`;
};

/** Largest count one option accepts. */
export const countCap = (s: Service) => s.pricing.max_each ?? MAX_COUNT;

export interface Choice {
  unit?: number;
  counts?: readonly number[];
}

/** The price a detail screen shows for the current choice, or null for quote services (priced in consultation). */
export function listPrice(s: Service, choice: Choice): number | null {
  const p = s.pricing;
  switch (p.type) {
    case 'fixed':
      return p.price ?? null;
    case 'unit':
      return p.units?.[choice.unit ?? 0]?.price ?? null;
    case 'counts':
      return countsPrice(s, choice.counts ?? []);
    case 'quote':
      return null;
  }
}

/** Minutes for the current choice (0 when nothing is picked or the service is quoted). */
export function listMinutes(s: Service, choice: Choice): number {
  const p = s.pricing;
  switch (p.type) {
    case 'fixed':
      return p.minutes ?? 0;
    case 'unit':
      return p.units?.[choice.unit ?? 0]?.minutes ?? 0;
    case 'counts':
      return countsMinutes(s, choice.counts ?? []);
    case 'quote':
      return 0;
  }
}

/** Built in for an API that does not send groups yet. Keep in step with the server's default catalogue. */
export const DEFAULT_SERVICE_GROUPS: readonly ServiceGroup[] = [
  {
    code: 'moving',
    title: { ko: '이사·입주 청소', en: 'Move-in & move-out cleaning' },
    chooser: 'move',
    icon: 'svc_move',
    services: ['move_in', 'move_out'],
    config: {
      build_age: { new: 'move_in', old: 'move_out' },
      home_types: ['one_two_room', 'apartment', 'villa_house'],
    },
  },
  {
    code: 'living',
    title: { ko: '거주 청소', en: 'Home cleaning' },
    chooser: 'list',
    icon: 'svc_living',
    services: ['bathroom', 'kitchen', 'whole_home', 'window'],
  },
  {
    code: 'appliance',
    title: { ko: '가전·가구 청소', en: 'Appliance & furniture cleaning' },
    chooser: 'list',
    icon: 'svc_appliance',
    services: ['aircon', 'mattress', 'sofa'],
  },
  {
    code: 'disinfection',
    title: { ko: '방역·소독', en: 'Disinfection' },
    chooser: 'list',
    icon: 'svc_disinfection',
    services: ['disinfection'],
  },
];

const isGroup = (g: unknown): g is ServiceGroup => {
  if (typeof g !== 'object' || g === null) return false;
  const r = g as Record<string, unknown>;
  return (
    typeof r.code === 'string' &&
    typeof r.title === 'object' &&
    r.title !== null &&
    typeof r.chooser === 'string' &&
    typeof r.icon === 'string' &&
    Array.isArray(r.services)
  );
};

/**
 * Parses a `GET /v1/service-groups` body. An empty or missing list gives the built-in groups;
 * a malformed row throws so the caller can fall back as a whole.
 */
export function parseServiceGroups(body: unknown): readonly ServiceGroup[] {
  const raw = typeof body === 'object' && body !== null ? (body as { groups?: unknown }).groups : undefined;
  if (!Array.isArray(raw) || raw.length === 0) return DEFAULT_SERVICE_GROUPS;
  const groups = raw.map((g: unknown) => {
    if (!isGroup(g)) throw new Error('service group row is malformed');
    return g;
  });
  return groups.filter((g) => g.active !== false).sort((a, b) => (a.sort_order ?? 0) - (b.sort_order ?? 0));
}

/** Built-in groups narrowed to the live catalogue: no tile may lead to a service the server does not offer. */
export function knownServicesOnly(groups: readonly ServiceGroup[], services: readonly Service[]): ServiceGroup[] {
  const live = new Set(services.map((sv) => sv.code));
  return groups
    .map((g) => ({ ...g, services: g.services.filter((code) => live.has(code)) }))
    .filter((g) => g.services.length > 0);
}

export const groupTitle = (g: ServiceGroup, lang: string) => g.title[lang] ?? g.title.ko ?? g.code;
