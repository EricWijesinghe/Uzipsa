import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { redirectRows, redirectText, type CutoverDoc, type CutoverRow } from '@uzipsa/api/src/dev';
import type { CutoverSignOffRow } from '@uzipsa/api';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import CutoverSignOffScreen, { signedCurrent } from '../src/screens/cutover-sign-off';
import CutoverScreen, { runLines, servedLine } from '../src/sections/dev/cutover';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

const RUN = {
  id: 'r2',
  committed_at: '2027-03-01T01:00:00Z',
  report_hash: 'abcdef0123456789',
  summary_ko: '원본: counselor',
};

const row = (over: Partial<CutoverRow> = {}): CutoverRow => ({
  source: 'counselor',
  on: false,
  announced_at: '2027-02-20T01:00:00Z',
  frozen_at: '2027-02-28T01:00:00Z',
  flipped_at: null,
  last_import: RUN,
  signed: null,
  missing: ['cutover_not_signed_off'],
  ...over,
});

const doc = (sources: CutoverRow[]): CutoverDoc => ({
  sources,
  redirects: [
    {
      host: 'counselor-old.example',
      source: 'counselor',
      target: '/',
      until: '2028-03-01T01:00:00Z',
      location: 'https://uzipsa.example/',
      state: 'live',
    },
  ],
  switch_on: true,
  keep_months: 12,
});

describe('cutover helpers', () => {
  it('reads the typed redirect list line by line', () => {
    expect(redirectRows('Old.Example counselor /\n\n  b.example brain /o/start  ')).toEqual([
      { host: 'old.example', source: 'counselor', target: '/' },
      { host: 'b.example', source: 'brain', target: '/o/start' },
    ]);
    expect(redirectRows('a.example counselor /\nb.example nope /')).toBe(2);
    expect(redirectRows('a.example counselor https://x.example/')).toBe(1);
    expect(redirectRows('a.example counselor')).toBe(1);
    expect(redirectRows('')).toEqual([]);
    expect(redirectText([{ host: 'a.example', source: 'brain', target: '/' }])).toBe('a.example brain /');
  });

  it('words the run, the sign-off and the served redirects', () => {
    expect(runLines(t, row())).toEqual([t('cutLastRun', { when: '2027-03-01 10:00' }), t('cutUnsigned')]);
    const signed = row({ signed: { batch_id: 'r2', at: '2027-03-01T02:00:00Z', by: '대표' } });
    expect(runLines(t, signed)[1]).toBe(t('cutSigned', { by: '대표', when: '2027-03-01 11:00' }));
    expect(runLines(t, row({ signed: { batch_id: 'r1', at: null, by: null } }))[1]).toBe(t('cutUnsigned'));
    expect(runLines(t, row({ last_import: null }))[0]).toBe(t('cutNoRun'));
    const served = doc([]).redirects[0]!;
    expect(servedLine(t, served)).toBe(
      `counselor-old.example → https://uzipsa.example/ · ${t('cutRedirLive', { until: '2028-03-01' })}`,
    );
    expect(servedLine(t, { ...served, state: 'waiting', until: null })).toContain(t('cutRedir_waiting'));
    const sign: CutoverSignOffRow = {
      source: 'brain',
      last_import: RUN,
      signed: { batch_id: 'r2', at: null, by: null },
    };
    expect(signedCurrent(sign)).toBe(true);
    expect(signedCurrent({ ...sign, last_import: null })).toBe(false);
  });

  it('lists the checklist for the developer and the sign-off for admins once the switch is on', () => {
    const slugs = (role: string, f: Record<string, boolean>, dev: boolean) =>
      groupsFor(role, f, dev).flatMap((g) => g.sections.map((s) => s.slug));
    expect(slugs('staff_admin', {}, true)).toContain('cutover');
    expect(slugs('staff_admin', {}, false)).not.toContain('cutover');
    expect(slugs('staff_admin', {}, false)).not.toContain('cutover-sign-off');
    expect(slugs('staff_admin', { cutover_tools: true }, false)).toContain('cutover-sign-off');
    expect(slugs('staff_consultant', { cutover_tools: true }, false)).not.toContain('cutover-sign-off');
    expect(findSection('cutover-sign-off', 'staff_admin', {}, false)).toBeUndefined();
  });
});

describe('cutover screens', () => {
  it('keeps the flip closed while a step is open and flips once the server allows it', async () => {
    const done = row({ missing: [], signed: { batch_id: 'r2', at: RUN.committed_at, by: '대표' } });
    let current = doc([row()]);
    const { calls } = await mount(<CutoverScreen />, {
      ...STEP_UP,
      'GET /v1/admin/cutover': () => ({ body: current }),
      'PUT /v1/admin/cutover/counselor/steps/announce': needsStepUp(doc([row({ announced_at: null })])),
      'POST /v1/admin/cutover/counselor/flip': needsStepUp(doc([{ ...done, on: true, flipped_at: RUN.committed_at }])),
    });
    expect(await screen.findByText(t('err_cutover_not_signed_off'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByRole('button', { name: t('cutFlip') }).props.accessibilityState?.disabled).toBe(true);
    expect(screen.getByText(servedLine(t, current.redirects[0]!))).toBeTruthy();

    await fireEvent.press(screen.getByText(t('cutAnnounce')));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/cutover/counselor/steps/announce')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/cutover/counselor/steps/announce')[1]?.body).toEqual({ done: false });

    current = doc([done]);
    await fireEvent.press(screen.getByText(t('cutAnnounce')));
    await waitFor(() =>
      expect(screen.getByRole('button', { name: t('cutFlip') }).props.accessibilityState?.disabled).toBe(false),
    );
    await fireEvent.press(screen.getByRole('button', { name: t('cutFlip') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/cutover/counselor/flip').length).toBeGreaterThan(0));
  });

  it('lets the owner sign the newest run with a step-up', async () => {
    const { calls } = await mount(<CutoverSignOffScreen />, {
      ...STEP_UP,
      'GET /v1/admin/cutover/sign-off': { sources: [{ source: 'cleanus', last_import: RUN, signed: null }] },
      'POST /v1/admin/cutover/cleanus/sign-off': needsStepUp({ source: 'cleanus', last_import: RUN, signed: null }),
    });
    expect(await screen.findByText(RUN.summary_ko)).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('cutSignBtn') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/cutover/cleanus/sign-off')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/cutover/cleanus/sign-off')[1]?.body).toEqual({
      batch_id: 'r2',
      report_hash: RUN.report_hash,
    });
  });
});
