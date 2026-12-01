import { describe, expect, it } from '@jest/globals';

import { ahead, canAnswer, dates, DAY_KEYS, dayTone, offDays, shortDate, WORKER_DAYS_AHEAD } from '../src/crew';

// 2030-01-10 23:30 KST = 14:30 UTC.
const NOW = Date.UTC(2030, 0, 10, 14, 30);

describe('worker pool helpers', () => {
  it('answers only pending days from today on', () => {
    expect(canAnswer({ status: 'pending', date: '2030-01-10' }, '2030-01-10')).toBe(true);
    expect(canAnswer({ status: 'pending', date: '2030-01-09' }, '2030-01-10')).toBe(false);
    expect(canAnswer({ status: 'accepted', date: '2030-01-11' }, '2030-01-10')).toBe(false);
  });

  it('labels and colours every day status', () => {
    expect(Object.keys(DAY_KEYS).sort()).toEqual(['accepted', 'auto_accepted', 'pending', 'rejected']);
    expect(dayTone('pending')).toBe('requested');
    expect(dayTone('rejected')).toBe('cancelled');
    expect(dayTone('auto_accepted')).toBe('paid');
  });

  it('counts Korean dates and locks days off where a day with a leader stands', () => {
    expect(ahead(6, NOW)).toEqual(['2030-01-10', '2030-01-16']);
    expect(dates(1, 2, NOW)).toEqual(['2030-01-11', '2030-01-12']);
    const off = offDays(
      [
        { date: '2030-01-11', status: 'accepted' },
        { date: '2030-01-12', status: 'rejected' },
      ],
      NOW,
    );
    expect(off).toHaveLength(WORKER_DAYS_AHEAD);
    expect(off[0]).toEqual({ date: '2030-01-11', locked: true });
    expect(off[1]).toEqual({ date: '2030-01-12', locked: false });
    expect(shortDate('2030-01-11')).toBe('01.11');
  });
});
