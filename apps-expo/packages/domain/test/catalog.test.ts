import { describe, expect, it } from '@jest/globals';
import {
  countsMinutes,
  countsPrice,
  DEFAULT_SERVICE_GROUPS,
  knownServicesOnly,
  SCOPE,
  SCOPE_GROUPS,
  scopeGroupFor,
  isScopeGroup,
  isListed,
  listMinutes,
  listPrice,
  parseServiceGroups,
  type Service,
} from '../src';

const sofa: Service = {
  code: 'sofa',
  pricing: {
    type: 'counts',
    multi_discount_bps: 1000,
    units: [
      { label_key: 'seat_1_2', minutes: 40, price: 79_000 },
      { label_key: 'seat_3', minutes: 90, price: 99_000 },
    ],
  },
};

describe('countsPrice', () => {
  it('is the plain sum for one item', () => {
    expect(countsPrice(sofa, [1, 0])).toBe(79_000);
  });
  it('takes the multi-item discount, rounded to 100 won, from two items', () => {
    // 178,000 × 10% = 17,800 -> 160,200
    expect(countsPrice(sofa, [1, 1])).toBe(160_200);
    // 237,000 × 10% = 23,700 -> 213,300
    expect(countsPrice(sofa, [3, 0])).toBe(213_300);
  });
  it('rounds the discount half up to 100 won', () => {
    const s: Service = { ...sofa, pricing: { ...sofa.pricing, multi_discount_bps: 333 } };
    // 158,000 × 3.33% = 5,261.4 -> 5,261 -> 5,300
    expect(countsPrice(s, [2, 0])).toBe(152_700);
  });
  it('is zero when nothing is picked', () => {
    expect(countsPrice(sofa, [0, 0])).toBe(0);
  });
});

describe('countsMinutes', () => {
  it('is at least an hour once something is picked', () => {
    expect(countsMinutes(sofa, [1, 0])).toBe(60);
    expect(countsMinutes(sofa, [1, 1])).toBe(130);
    expect(countsMinutes(sofa, [0, 0])).toBe(0);
  });
});

describe('listPrice / listMinutes', () => {
  const fixed: Service = { code: 'kitchen', pricing: { type: 'fixed', price: 45_000, minutes: 120 } };
  const unit: Service = {
    code: 'aircon',
    pricing: {
      type: 'unit',
      units: [
        { label_key: 'wall', minutes: 60, price: 70_000 },
        { label_key: 'stand', minutes: 90, price: 110_000 },
      ],
    },
  };
  it('reads fixed, unit, counts and quote services', () => {
    expect(listPrice(fixed, {})).toBe(45_000);
    expect(listMinutes(fixed, {})).toBe(120);
    expect(listPrice(unit, { unit: 1 })).toBe(110_000);
    expect(listMinutes(unit, { unit: 1 })).toBe(90);
    expect(listPrice(sofa, { counts: [1, 1] })).toBe(160_200);
    expect(listPrice({ code: 'move_in', pricing: { type: 'quote' } }, {})).toBeNull();
  });
  it('lists every service with a fixed price and leaves quote services out', () => {
    expect([fixed, unit, sofa].every(isListed)).toBe(true);
    expect(isListed({ code: 'move_in', pricing: { type: 'quote' } })).toBe(false);
  });
});

describe('parseServiceGroups', () => {
  it('falls back to the built-in groups for an empty body', () => {
    expect(parseServiceGroups(null)).toBe(DEFAULT_SERVICE_GROUPS);
    expect(parseServiceGroups({ groups: [] })).toBe(DEFAULT_SERVICE_GROUPS);
  });
  it('drops inactive groups and sorts by sort_order', () => {
    const g = (code: string, sort_order: number, active = true) => ({
      code,
      sort_order,
      active,
      title: { ko: code },
      chooser: 'list',
      icon: 'svc_x',
      services: [],
    });
    const out = parseServiceGroups({ groups: [g('b', 2), g('a', 1), g('c', 0, false)] });
    expect(out.map((x) => x.code)).toEqual(['a', 'b']);
  });
  it('throws on a malformed row', () => {
    expect(() => parseServiceGroups({ groups: [{ code: 'x' }] })).toThrow();
  });
});

describe('knownServicesOnly', () => {
  it('drops built-in services the live catalogue lacks, and groups left empty', () => {
    const live: Service[] = [
      { code: 'move_in', pricing: { type: 'fixed', price: 1, minutes: 1 } },
      { code: 'kitchen', pricing: { type: 'fixed', price: 1, minutes: 1 } },
    ];
    const groups = knownServicesOnly(DEFAULT_SERVICE_GROUPS, live);
    expect(groups.map((g) => [g.code, g.services])).toEqual([
      ['moving', ['move_in']],
      ['living', ['kitchen']],
    ]);
  });
});

describe('service scope', () => {
  it('maps each service to its kind of clean, and every kind lists items', () => {
    expect(
      ['move_in', 'move_out', 'bathroom', 'kitchen', 'whole_home', 'window', 'disinfection', 'sofa'].map(scopeGroupFor),
    ).toEqual(['move', 'move', 'bathKitchen', 'bathKitchen', 'wholeHome', 'window', 'disinfection', 'studio']);
    for (const g of SCOPE_GROUPS) expect(Object.values(SCOPE[g]).flat().length).toBeGreaterThan(0);
    expect(isScopeGroup('move')).toBe(true);
    expect(isScopeGroup('nope')).toBe(false);
  });
});
