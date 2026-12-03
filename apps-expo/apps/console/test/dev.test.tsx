import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { base64Bytes, heartbeatArg, passphraseHex, scheduleArg, waitHostJob, type HostJob } from '@uzipsa/api/src/dev';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor, isGated } from '../src/nav';
import { dnsLines, moveNote, typedDomain, typedWorkHost, valueRows } from '../src/sections/dev/domains';
import { jobReason, jobState, kindLabel } from '../src/sections/dev/jobs';
import ServerScreen, { endNote, seoulStamp } from '../src/sections/dev/server';
import SetupWizardScreen, { appLinksBody, payoutOn, setupProgress, storeChanged } from '../src/sections/dev/setup';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const mockSaveBlob = jest.fn();
jest.mock('../src/files', () => ({
  pickFile: async () => null,
  saveBlob: (blob: Blob, name: string) => mockSaveBlob(blob, name),
}));

const job = (over: Partial<HostJob> = {}): HostJob => ({
  id: 'j1',
  kind: 'update',
  arg: '',
  state: 'ok',
  step: null,
  created_at: '2030-01-10T01:00:00Z',
  ...over,
});

/** The developer's job route: the password first, as a replayable 403 carries no `stepup_required`. */
const jobRoute = (c: FakeCall) =>
  c.headers.get('X-Step-Up') === 'su1'
    ? { status: 202, body: job({ id: 'new', kind: (c.body as { kind: string }).kind, state: 'queued' }) }
    : { status: 403 };

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('nav', () => {
  it('lists 서버 업데이트 and 설정 마법사 for the developer only, and their links wait for the flag', () => {
    const slugs = (role: string, dev: boolean) =>
      groupsFor(role, {}, dev).flatMap((g) => g.sections.map((s) => s.slug));
    expect(slugs('staff_admin', true)).toEqual(expect.arrayContaining(['server', 'setup']));
    expect(slugs('staff_admin', false)).not.toContain('server');
    expect(slugs('staff_consultant', true)).not.toContain('setup');
    expect(findSection('server', 'staff_admin', {}, false)).toBeUndefined();
    expect(findSection('setup', 'staff_admin', {}, true)?.label).toBe('navSetupWizard');
    expect(isGated('server')).toBe(true);
  });
});

describe('server job helpers', () => {
  it('builds the agent arguments and refuses what the agent would', () => {
    expect(scheduleArg('tue', ' 05:30 ')).toBe('tue@05:30');
    expect(scheduleArg('off', 'x')).toBe('off');
    expect(scheduleArg('tue', '24:00')).toBeNull();
    expect(scheduleArg('mon', '4:00')).toBeNull();
    expect(scheduleArg('daily', '04:00')).toBe('daily@04:00');
    expect(scheduleArg('daily', '4:00')).toBeNull();
    expect(scheduleArg('everyday', '04:00')).toBeNull();
    expect(heartbeatArg(' https://hb.example.com/ping/abc ')).toBe('https://hb.example.com/ping/abc');
    expect(heartbeatArg('off')).toBe('off');
    expect(heartbeatArg('https://hb.example.com/?a=b')).toBeNull();
    expect(heartbeatArg('http://hb.example.com')).toBeNull();
    expect(passphraseHex('키 a')).toBe('ed82a42061');
    expect(Array.from(base64Bytes('AAEC\n'))).toEqual([0, 1, 2]);
  });

  it('words kinds, states and reasons', () => {
    expect(kindLabel(t, 'update')).toBe(t('hjKindUpdate'));
    expect(kindLabel(t, 'mystery')).toBe('mystery');
    expect(jobState(t, 'running')).toEqual({ label: t('hjStateRunning'), tone: 'requested' });
    expect(jobState(t, 'odd').label).toBe(t('hjStateCheck'));
    expect(jobReason(t, { state: 'unknown', step: null })).toBe(t('hjAgentSilent'));
    expect(jobReason(t, { state: 'failed', step: '  disk full ' })).toBe('disk full');
    expect(jobReason(t, { state: 'failed', step: ' ' })).toBeNull();
    expect(seoulStamp('2030-01-10T01:00:00Z')).toBe('2030-01-10 10:00');
    expect(seoulStamp('nope')).toBe('');
  });

  it('ends a waited job with the right note', () => {
    const failed = (why: string) => `failed: ${why}`;
    expect(endNote(t, job(), 'done', failed)).toEqual({ text: 'done', bad: false });
    expect(endNote(t, job({ state: 'queued' }), 'done', failed).bad).toBe(true);
    expect(endNote(t, job({ state: 'running' }), 'done', failed).text).toBe(t('srStillRunning'));
    expect(endNote(t, job({ state: 'rejected' }), 'done', failed).text).toBe(t('srOldTools'));
    expect(endNote(t, job({ state: 'failed', step: 'payout pending' }), 'done', failed).text).toBe(
      'failed: payout pending',
    );
    expect(endNote(t, job({ state: 'failed' }), 'done', failed).text).toBe(`failed: ${t('cRbDomainNoReason')}`);
  });

  it('waits for a final state, asks again through a restart, and gives up on an unclaimed job', async () => {
    const states = ['queued', 'running', 'gone', 'ok'];
    const { api } = fakeApi((c) => {
      if (c.path !== '/v1/admin/host/jobs/j1') return undefined;
      const s = states.shift();
      return s === 'gone' ? { status: 502 } : { body: job({ state: s ?? 'ok' }) };
    }, 'console');
    expect((await waitHostJob(api, 'j1', { pollMs: 1 })).state).toBe('ok');

    const stuck = fakeApi(() => ({ body: job({ state: 'queued' }) }), 'console').api;
    expect((await waitHostJob(stuck, 'j1', { pollMs: 1, claimMs: 5 })).state).toBe('queued');
    const running = fakeApi(() => ({ body: job({ state: 'running' }) }), 'console').api;
    expect((await waitHostJob(running, 'j1', { until: ['running'] })).state).toBe('running');
    expect((await waitHostJob(running, 'j1', { pollMs: 1, alive: () => false })).state).toBe('running');
    const refused = fakeApi(() => ({ status: 403, body: { error: { code: 'forbidden' } } }), 'console').api;
    await expect(waitHostJob(refused, 'j1')).rejects.toMatchObject({ code: 'forbidden' });
  });
});

describe('서버 업데이트', () => {
  it('asks the password before each job and sends one update, channel and schedule', async () => {
    const { calls } = await mount(<ServerScreen />, {
      ...STEP_UP,
      'GET /v1/admin/host/jobs': {
        jobs: [job({ kind: 'channel', arg: 'beta' }), job({ id: 'j2', kind: 'domain-check' })],
      },
      'POST /v1/admin/host/jobs': jobRoute,
    });
    expect(await screen.findByText(`${t('cRbKindChannel')} · beta`)).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('cRbKindDomainCheck'))).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: t('devUpdateLogAll') }));
    expect(await screen.findByText(t('cRbKindDomainCheck'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('hjUpdateNow') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(1));
    const first = sent(calls, 'POST /v1/admin/host/jobs')[0]!;
    expect(first.body).toEqual({ kind: 'update', arg: '' });
    expect(first.headers.get('X-Step-Up')).toBe('su1');
    expect(first.headers.get('Idempotency-Key')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cRbChannelBeta') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('cRbApply') })[0]!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[1]?.body).toEqual({ kind: 'channel', arg: 'beta' });

    await fireEvent.changeText(screen.getByLabelText(t('cRbTime')), '25:00');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cRbApply') })[1]!);
    expect(await screen.findByText(t('cRbInvalidTime'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('cRbDays').split(',')[1]! }));
    await fireEvent.changeText(screen.getByLabelText(t('cRbTime')), '05:30');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cRbApply') })[1]!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(3));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[2]?.body).toEqual({ kind: 'schedule', arg: 'tue@05:30' });
    await fireEvent.press(screen.getByRole('button', { name: t('cRbDaily') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('cRbApply') })[1]!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(4));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[3]?.body).toEqual({ kind: 'schedule', arg: 'daily@05:30' });
  });

  it('turns 지금 업데이트 off while an update runs, and a closed password dialog sends nothing', async () => {
    const { calls } = await mount(<ServerScreen />, {
      ...STEP_UP,
      'GET /v1/admin/host/jobs': { jobs: [job({ state: 'running', step: '이미지 받는 중' })] },
      'POST /v1/admin/host/jobs': jobRoute,
    });
    expect(await screen.findByText(/이미지 받는 중/)).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByRole('button', { name: t('hjUpdateNow') }).props.accessibilityState?.disabled).toBe(true);
    await fireEvent.press(screen.getByRole('button', { name: t('cRbSkipUpdate') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('cStepUpCancel') }));
    await waitFor(() => expect(screen.queryByLabelText(t('cPassword'))).toBeNull());
    expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(0);
  });

  it('checks the key-copy passphrase before queuing anything', async () => {
    const { calls } = await mount(<ServerScreen />, {
      ...STEP_UP,
      'GET /v1/admin/host/jobs': { jobs: [] },
      'POST /v1/admin/host/jobs': jobRoute,
    });
    await fireEvent.changeText(await screen.findByLabelText(t('srKeysPass')), 'short');
    await fireEvent.press(screen.getByRole('button', { name: t('srKeysButton') }));
    expect(await screen.findByText(t('srKeysPassShort'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('srKeysPass')), 'long enough pass');
    await fireEvent.changeText(screen.getByLabelText(t('srKeysPassAgain')), 'long enough pazz');
    await fireEvent.press(screen.getByRole('button', { name: t('srKeysButton') }));
    expect(await screen.findByText(t('srKeysPassMismatch'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(0);
  });
});

describe('서버 업데이트: rollback, key copy and a failed job list', () => {
  /** The rollback button and the one in its confirm dialog share a name; the dialog's comes last. */
  const lastButton = (name: string) => screen.getAllByRole('button', { name }).at(-1)!;
  const disabled = (name: string) => screen.getAllByRole('button', { name })[0]!.props.accessibilityState?.disabled;

  it('confirms a rollback, queues it after the password and waits for its end', async () => {
    const { calls } = await mount(<ServerScreen />, {
      ...STEP_UP,
      'GET /v1/admin/host/jobs': { jobs: [] },
      'POST /v1/admin/host/jobs': jobRoute,
      'GET /v1/admin/host/jobs/new': job({ id: 'new', kind: 'rollback', state: 'ok' }),
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('srRollbackButton') }));
    await fireEvent.press(lastButton(t('srRollbackButton')));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[0]?.body).toEqual({ kind: 'rollback', arg: '' });
    expect(await screen.findByText(t('srRollbackDone'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('keeps the cards and turns rollback off while a rollback runs, through a failed job list', async () => {
    let gets = 0;
    await mount(<ServerScreen />, {
      'GET /v1/admin/host/jobs': () => {
        gets += 1;
        if (gets === 2) return { status: 503, body: { error: { code: 'unavailable' } } };
        return { body: { jobs: [job({ id: 'r1', kind: 'rollback', state: gets === 1 ? 'running' : 'ok' })] } };
      },
    });
    await waitFor(() => expect(disabled(t('srRollbackButton'))).toBe(true));
    // The running job polls again; that answer fails while the API restarts.
    await waitFor(() => expect(gets).toBe(2), { timeout: 6_000 });
    expect(await screen.findByRole('button', { name: t('retry') })).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByRole('button', { name: t('srKeysButton') })).toBeTruthy();
    expect(disabled(t('srRollbackButton'))).toBe(true);
    await fireEvent.press(screen.getByRole('button', { name: t('retry') }));
    await waitFor(() => expect(disabled(t('srRollbackButton'))).toBe(false));
  });

  const keyRoutes = (output: unknown) => ({
    ...STEP_UP,
    'GET /v1/admin/host/jobs': { jobs: [] },
    'POST /v1/admin/host/jobs': jobRoute,
    'GET /v1/admin/host/jobs/new': job({ id: 'new', kind: 'keys-backup', state: 'ok' }),
    'GET /v1/admin/host/jobs/new/output': output,
    'POST /v1/admin/host/jobs/new/kept': {},
  });

  async function askKeyCopy() {
    await fireEvent.changeText(await screen.findByLabelText(t('srKeysPass')), 'long enough pass');
    await fireEvent.changeText(screen.getByLabelText(t('srKeysPassAgain')), 'long enough pass');
    await fireEvent.press(screen.getByRole('button', { name: t('srKeysButton') }));
    await stepUp();
  }

  it('downloads the key copy once and records it as kept on the developer word', async () => {
    mockSaveBlob.mockClear();
    const { calls } = await mount(<ServerScreen />, keyRoutes({ text: 'cGFzcw==' }));
    await askKeyCopy();
    await waitFor(() => expect(mockSaveBlob).toHaveBeenCalledTimes(1));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[0]?.body).toEqual({
      kind: 'keys-backup',
      arg: passphraseHex('long enough pass'),
    });
    expect(String(mockSaveBlob.mock.calls[0]?.[1])).toMatch(/^uzipsa-keys-\d+\.env\.enc$/);
    await fireEvent.press(await screen.findByRole('button', { name: t('srKeysKept') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs/new/kept')).toHaveLength(1));
    // The toast and the card note both say it.
    expect((await screen.findAllByText(t('srKeysDone'))).length).toBeGreaterThan(0);
  });

  it('records nothing when the developer cancels after the download', async () => {
    mockSaveBlob.mockClear();
    const { calls } = await mount(<ServerScreen />, keyRoutes({ text: 'cGFzcw==' }));
    await askKeyCopy();
    await waitFor(() => expect(mockSaveBlob).toHaveBeenCalledTimes(1));
    await fireEvent.press(await screen.findByRole('button', { name: t('cancel') }));
    expect(await screen.findByText(t('srKeysNotKept'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/admin/host/jobs/new/kept')).toHaveLength(0);
  });

  it('says the copy failed when its output is gone, and saves nothing', async () => {
    mockSaveBlob.mockClear();
    await mount(
      <ServerScreen />,
      keyRoutes(() => ({ status: 404, body: { error: { code: 'not_found' } } })),
    );
    await askKeyCopy();
    expect(await screen.findByText(t('srKeysFailed', { reason: t('cRbDomainNoReason') }))).toBeTruthy();
    expectAccessiblePressables();
    expect(mockSaveBlob).not.toHaveBeenCalled();
  });
});

describe('설정 마법사', () => {
  it('counts the steps, words the store notice and the payout switch', () => {
    const d = {
      business: { name: '우집사' },
      integrations: [
        { code: 'tosspayments', configured: true },
        { code: 'solapi', configured: false },
        { code: 'kakao', configured: true },
      ],
    };
    expect(setupProgress(d)).toEqual({ done: 2, total: 3 });
    expect(setupProgress({})).toEqual({ done: 0, total: 1 });
    expect(storeChanged(t, [])).toBe(t('cRbStoreNone'));
    expect(storeChanged(t, ['name', 'odd'])).toBe(t('cRbStoreChanged', { items: `${t('cRbStoreItemName')}, odd` }));
    expect(payoutOn({ env: true })).toBe(true);
    expect(payoutOn(null)).toBe(false);
    expect(appLinksBody({ certs: ' AA:BB \n\n', team: ' ', packages: 'kr.a\nkr.b', bundles: '' })).toEqual({
      android_cert_sha256: ['AA:BB'],
      apple_team_id: null,
      android_packages: ['kr.a', 'kr.b'],
      ios_bundle_ids: [],
    });
  });

  it('checks domains and DNS answers the way the agent does', () => {
    expect(typedDomain(' New.Example.co.kr ', 'old.example.com')).toBe('new.example.co.kr');
    expect(typedDomain('old.example.com', 'old.example.com')).toBeNull();
    expect(typedDomain('https://x.com', '')).toBeNull();
    expect(typedWorkHost('work.example.com', 'example.com')).toBe('work.example.com');
    expect(typedWorkHost('www.example.com', 'example.com')).toBeNull();
    expect(dnsLines(t, { server_ip: '1.2.3.4', a: ['1.2.3.4'], aaaa_ok: false })).toEqual([
      { text: t('cRbDomainDnsOk', { ip: '1.2.3.4' }), bad: false },
      { text: t('cRbDomainDnsAaaa'), bad: true },
    ]);
    expect(dnsLines(t, { server_ip: '1.2.3.4', a: [] })[0]).toEqual({
      text: t('cRbDomainDnsBad', { ip: '1.2.3.4', found: t('cRbDomainDnsNone') }),
      bad: true,
    });
    expect(moveNote(t, job(), 'new.example.com').text).toBe(t('cRbDomainDone', { domain: 'new.example.com' }));
    expect(moveNote(t, job({ state: 'rejected' }), 'x').text).toBe(t('cRbDomainOldAgent'));
    expect(moveNote(t, job({ state: 'rejected', step: 'dns' }), 'x').text).toBe(
      t('cRbDomainRejected', { reason: 'dns' }),
    );
    expect(moveNote(t, job({ state: 'rolled_back', step: 'no answer' }), 'x').bad).toBe(true);
    expect(moveNote(t, job({ state: 'running' }), 'x').text).toBe(t('cRbDomainLost'));
    expect(moveNote(t, job({ state: 'failed' }), 'x').text).toBe(
      t('cRbDomainFailed', { reason: t('cRbDomainNoReason') }),
    );
    expect(valueRows('웹훅', 'https://a.example/v1/hook')).toEqual([
      { label: '웹훅', value: 'https://a.example/v1/hook' },
    ]);
    expect(valueRows('변수', 'APP_HOST=a.example\nhttps://a.example/x/y')).toEqual([
      { label: 'APP_HOST', value: 'a.example' },
      { label: 'y', value: 'https://a.example/x/y' },
    ]);
  });

  it('acks the store build, switches Toss payouts and ticks the checklist, each with the password again', async () => {
    const { calls } = await mount(<SetupWizardScreen />, {
      ...STEP_UP,
      'GET /v1/admin/setup': {
        business: { name: '우집사' },
        integrations: [{ code: 'tosspayments', configured: true }],
        store_build: { changed: ['name'], acked_at: null, build_url: null },
        heartbeat_configured: false,
        payout_toss_switch: { on: false },
      },
      'GET /v1/admin/app-links': { android_cert_sha256: [], apple_team_id: null, source: 'env' },
      'GET /v1/admin/domains': {
        current: 'uzipsa.co.kr',
        aliases: [{ host: 'old.example.com' }],
        checklist: [{ id: 'pg_site_url', done: false, value: 'https://uzipsa.co.kr' }],
        edge: { work_host: 'work.uzipsa.co.kr', split: 'off' },
      },
      'POST /v1/admin/setup/store-build/ack': needsStepUp({ changed: [] }),
      'PUT /v1/admin/setup/payout/switch': needsStepUp({ on: true }),
      'PUT /v1/admin/domains/checklist/pg_site_url': needsStepUp({ ok: true }),
    });
    expect(await screen.findByText(t('cSetupAllDone'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cRbStoreChanged', { items: t('cRbStoreItemName') }))).toBeTruthy();
    expect(await screen.findByText(t('cRbWorkCurrent', { host: 'work.uzipsa.co.kr' }))).toBeTruthy();
    expect(screen.getByText(t('cRbWorkSplitOff'))).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText(t('cRbStoreBuildUrl')), 'https://builds.example/1');
    await fireEvent.press(screen.getByRole('button', { name: t('cRbStoreAck') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/setup/store-build/ack')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/setup/store-build/ack')[1]?.body).toEqual({
      build_url: 'https://builds.example/1',
    });

    // The fake server takes the same token again (the real one burns it and asks once more): no second prompt here.
    await fireEvent(screen.getByLabelText(t('cRbPayoutSwitch')), 'valueChange', true);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/setup/payout/switch')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/setup/payout/switch')[0]?.body).toEqual({ on: true });
    expect(sent(calls, 'PUT /v1/admin/setup/payout/switch')[0]?.headers.get('X-Step-Up')).toBe('su1');

    await fireEvent.press(screen.getByRole('checkbox', { name: t('cRbCheck_pg_site_url') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/domains/checklist/pg_site_url')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/domains/checklist/pg_site_url')[0]?.body).toEqual({ done: true });
  });

  it('sets a heartbeat through a server job and refuses a URL the agent would drop', async () => {
    const { calls } = await mount(<SetupWizardScreen />, {
      ...STEP_UP,
      'GET /v1/admin/setup': { business: {}, integrations: [], heartbeat_configured: false },
      'GET /v1/admin/app-links': { android_cert_sha256: [] },
      'GET /v1/admin/domains': { current: 'uzipsa.co.kr', aliases: [], checklist: [], edge: null },
      'POST /v1/admin/host/jobs': jobRoute,
    });
    const field = await screen.findByLabelText(t('cRbHeartbeatUrl'));
    await fireEvent.changeText(field, 'https://hb.example.com/?k=v');
    await fireEvent.press(screen.getAllByRole('button', { name: t('save') })[0]!);
    expect(await screen.findByText(t('cRbHeartbeatInvalid'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(field, 'https://hb.example.com/ping');
    await fireEvent.press(screen.getAllByRole('button', { name: t('save') })[0]!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/host/jobs')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/host/jobs')[0]?.body).toEqual({
      kind: 'heartbeat',
      arg: 'https://hb.example.com/ping',
    });
    expect(screen.getByText(t('cRbWorkNone', { domain: 'uzipsa.co.kr' }))).toBeTruthy();
  });
});
