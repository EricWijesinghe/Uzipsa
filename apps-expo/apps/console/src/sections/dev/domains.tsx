// 도메인 (developer, 설정 마법사): the current address, former addresses that still answer (closed one by one once the
// store apps use the new one), moving to a new domain after a DNS check, the to-do list after a move, and the work host
// (직원용 주소) with the console split. DNS checks and moves are server jobs; ported from setup_domain*.dart and
// setup_work_host.dart of the previous console.

import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { useApi, type Json } from '@uzipsa/api';
import {
  DOMAIN_RE,
  domains,
  hostJobOutput,
  retireDomain,
  tickDomainChecklist,
  waitHostJob,
  type HostJob,
} from '@uzipsa/api/src/dev';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { CheckRow, PrimaryButton, SecondaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { adminKey, Card, LabeledField, Loaded, Muted, Reveal, str, useAdmin, useRun } from '../../kit';
import { jobReason } from './jobs';
import { useAlive, useJob } from './server';

/** A domain move restarts the API; the agent allows it this long before the screen leaves it to the update log. */
const MOVE_WAIT_MS = 30 * 60_000;

const CHECKLIST: Record<string, MessageKey> = {
  toss_payments_webhook: 'cRbCheck_toss_payments_webhook',
  toss_payouts_webhook: 'cRbCheck_toss_payouts_webhook',
  pg_site_url: 'cRbCheck_pg_site_url',
  naver_callback: 'cRbCheck_naver_callback',
  naver_service_url: 'cRbCheck_naver_service_url',
  kakao_site_domain: 'cRbCheck_kakao_site_domain',
  google_consent: 'cRbCheck_google_consent',
  search_console: 'cRbCheck_search_console',
  naver_search_advisor: 'cRbCheck_naver_search_advisor',
  apple_notifications: 'cRbCheck_apple_notifications',
  app_store_urls: 'cRbCheck_app_store_urls',
  play_urls: 'cRbCheck_play_urls',
  ms_store_urls: 'cRbCheck_ms_store_urls',
  github_store_vars: 'cRbCheck_github_store_vars',
  alimtalk_links: 'cRbCheck_alimtalk_links',
  dns_keep_old: 'cRbCheck_dns_keep_old',
  work_host_dns: 'cRbCheck_work_host_dns',
  version_floor: 'cRbCheck_version_floor',
};

/** The new domain as typed, lowercased, when it is a domain and not the current one; else null. */
export function typedDomain(text: string, current: string): string | null {
  const d = text.trim().toLowerCase();
  return DOMAIN_RE.test(d) && d !== current ? d : null;
}

/** A work host must be a domain other than the service address and its www. */
export function typedWorkHost(text: string, domain: string): string | null {
  const h = text.trim().toLowerCase();
  return DOMAIN_RE.test(h) && h !== domain && h !== `www.${domain}` ? h : null;
}

/** The DNS check line(s): does the A record point at this server, and is a stray AAAA record in the way. */
export function dnsLines(t: T, r: Json): { text: string; bad: boolean }[] {
  const ip = str(r.server_ip);
  const a = Array.isArray(r.a) ? r.a.map(str) : [];
  const out = [
    a.includes(ip)
      ? { text: t('cRbDomainDnsOk', { ip }), bad: false }
      : { text: t('cRbDomainDnsBad', { ip, found: a.length ? a.join(', ') : t('cRbDomainDnsNone') }), bad: true },
  ];
  if (r.aaaa_ok === false) out.push({ text: t('cRbDomainDnsAaaa'), bad: true });
  return out;
}

/** The move's end as one line: done, rolled back, refused (an old agent gives no reason), or failed. */
export function moveNote(t: T, job: HostJob, domain: string): { text: string; bad: boolean } {
  const why = jobReason(t, job);
  const reason = why ?? t('cRbDomainNoReason');
  switch (job.state) {
    case 'ok':
      return { text: t('cRbDomainDone', { domain }), bad: false };
    case 'rolled_back':
      return { text: t('cRbDomainRolledBack', { reason }), bad: true };
    case 'rejected':
      return { text: why === null ? t('cRbDomainOldAgent') : t('cRbDomainRejected', { reason }), bad: true };
    case 'running':
    case 'queued':
      return { text: t('cRbDomainLost'), bad: true };
    default:
      return { text: t('cRbDomainFailed', { reason }), bad: true };
  }
}

/** Reads the domains again after a move or a work host change finished on the server. */
function useDomainsRefresh() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: adminKey('domains') });
}

export function DomainCard({ business }: { business: Json }) {
  const q = useAdmin(['domains'], domains);
  const { t } = useT();
  return (
    <Card title={t('cRbDomainTitle')}>
      <Loaded query={q}>{(d) => <DomainBody data={d} business={business} />}</Loaded>
    </Card>
  );
}

function DomainBody({ data, business }: { data: Json; business: Json }) {
  const { t } = useT();
  const current = str(data.current);
  const aliases = (Array.isArray(data.aliases) ? data.aliases : []) as Json[];
  const checklist = (Array.isArray(data.checklist) ? data.checklist : []) as Json[];
  return (
    <>
      <Txt>{t('cRbDomainCurrent', { host: current })}</Txt>
      {aliases.length > 0 ? (
        <View style={s.block}>
          <Txt variant="label" color={light.inkSoft}>
            {t('cRbDomainAliases')}
          </Txt>
          {aliases.map((a) => (
            <AliasRow key={str(a.host)} host={str(a.host)} business={business} />
          ))}
        </View>
      ) : null}
      <MoveSection current={current} />
      {checklist.length > 0 && aliases.length > 0 ? <Checklist items={checklist} /> : null}
      <WorkHostSection edge={(data.edge ?? null) as Json | null} domain={current} />
    </>
  );
}

// ---- 도메인 바꾸기 ----

function MoveSection({ current }: { current: string }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const alive = useAlive();
  const refresh = useDomainsRefresh();
  const { queue, busy } = useJob();
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState('');
  const [invalid, setInvalid] = useState(false);
  const [checking, setChecking] = useState(false);
  const [dns, setDns] = useState<Json | null>(null);
  const [moving, setMoving] = useState<{ id: string; domain: string } | null>(null);
  const [note, setNote] = useState<{ text: string; bad: boolean; lost?: boolean; done?: string } | null>(null);

  const check = async () => {
    const d = typedDomain(text, current);
    setInvalid(d === null);
    setDns(null);
    if (!d) return;
    setChecking(true);
    try {
      // A DNS check changes nothing on the server, but it is still a developer job (password asked first).
      const job = await queue('domain-check', d, { done: undefined });
      if (!job) return;
      const end = await waitHostJob(api, job.id, { alive });
      const out = end.state === 'ok' ? await hostJobOutput(api, job.id) : null;
      let parsed: unknown = null;
      try {
        parsed = out === null ? null : JSON.parse(out);
      } catch {
        parsed = null;
      }
      if (!alive()) return;
      if (parsed && typeof parsed === 'object') setDns(parsed as Json);
      else toast(t('cRbDomainFailed', { reason: jobReason(t, end) ?? t('cRbDomainNoReason') }));
    } catch (e) {
      if (alive()) toast(error(e));
    } finally {
      if (alive()) setChecking(false);
    }
  };

  const follow = async (id: string, domain: string) => {
    setNote({ text: t('cRbDomainRunning'), bad: false });
    try {
      let job = await waitHostJob(api, id, { until: ['running'], alive });
      if (job.state === 'running') job = await waitHostJob(api, id, { limitMs: MOVE_WAIT_MS, alive });
      if (!alive()) return;
      const n = moveNote(t, job, domain);
      setNote({
        ...n,
        lost: job.state === 'running' || job.state === 'queued',
        done: job.state === 'ok' ? domain : undefined,
      });
      if (job.state === 'ok') {
        setEditing(false);
        refresh();
      }
    } catch (e) {
      if (!alive()) return;
      setNote({ text: t('cRbDomainLost'), bad: true, lost: true });
      toast(error(e));
    }
  };

  const startMove = async () => {
    const d = typedDomain(text, current);
    if (!d || dns?.domain !== d) return;
    const job = await queue('domain-set', d, { done: 'cRbDomainRunning' });
    if (!job) return;
    setMoving({ id: job.id, domain: d });
    await follow(job.id, d);
  };

  const going = moving !== null && note?.lost !== true && note?.done === undefined && !note?.bad;
  return (
    <View style={s.block}>
      <Reveal show={!editing}>
        <View style={s.row}>
          <SecondaryButton label={t('cRbDomainChange')} onPress={() => setEditing(true)} />
        </View>
      </Reveal>
      <Reveal show={editing}>
        <View style={s.block}>
          <LabeledField
            label={t('cRbDomainNew')}
            value={text}
            onChangeText={(v) => {
              setText(v);
              setDns(null);
            }}
            editable={!going}
            inputMode="url"
            autoCapitalize="none"
            autoCorrect={false}
            hint={invalid ? t('cRbDomainInvalid') : undefined}
          />
          <View style={s.row}>
            <SecondaryButton
              label={checking ? t('cRbDomainChecking') : t('cRbDomainCheck')}
              onPress={() => void check()}
              disabled={checking || going || busy}
            />
          </View>
          <Reveal show={dns !== null}>
            <View style={s.block}>
              {dns
                ? dnsLines(t, dns).map((l) => (
                    <Txt key={l.text} color={l.bad ? light.danger : light.inkSoft}>
                      {l.text}
                    </Txt>
                  ))
                : null}
            </View>
          </Reveal>
          <Reveal show={dns?.match === true}>
            <View style={s.block}>
              <Txt variant="label">{t('cRbDomainWhatTitle')}</Txt>
              <Muted>{t('cRbDomainWhatList')}</Muted>
              <View style={s.row}>
                <PrimaryButton
                  compact
                  label={t('cRbDomainApply')}
                  onPress={() => void startMove()}
                  disabled={going || busy}
                />
              </View>
            </View>
          </Reveal>
        </View>
      </Reveal>
      <Reveal show={note !== null}>
        {note ? (
          <View style={s.block}>
            <Txt color={note.bad ? light.danger : light.inkSoft}>{note.text}</Txt>
            <Reveal show={!!(note.lost && moving)}>
              {moving ? (
                <TextButton label={t('cRbDomainFollow')} onPress={() => void follow(moving.id, moving.domain)} />
              ) : null}
            </Reveal>
            <Reveal show={!!note.done}>
              <TextButton
                label={t('cRbDomainOpenNew')}
                onPress={() => note.done && void Linking.openURL(`https://${note.done}/admin/`)}
              />
            </Reveal>
          </View>
        ) : null}
      </Reveal>
    </View>
  );
}

// ---- 예전 주소 닫기 ----

function AliasRow({ host, business }: { host: string; business: Json }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [asking, setAsking] = useState(false);
  const [sure, setSure] = useState(false);
  const floor = (app: string) => {
    const v = str((((business.app_versions ?? {}) as Json)[app] as Json | undefined)?.min_app_version);
    return v === '' ? '-' : v;
  };
  const retire = async () => {
    const ok = await run(() => retireDomain(api, host), { done: 'cRbRetired' });
    if (ok !== undefined) setAsking(false);
  };
  return (
    <View style={s.alias}>
      <Txt style={s.grow}>{host}</Txt>
      <TextButton
        label={t('cRbDomainRetire')}
        onPress={() => {
          setSure(false);
          setAsking(true);
        }}
      />
      <GlassDialog
        visible={asking}
        title={t('cRbRetireTitle', { host })}
        body={t('cRbRetireBody', { customer: floor('customer'), partner: floor('partner') })}
        confirmLabel={t('cRbDomainRetire')}
        cancelLabel={t('cancel')}
        danger
        busy={busy}
        confirmDisabled={!sure}
        onCancel={() => setAsking(false)}
        onConfirm={() => void retire()}
      >
        <CheckRow label={t('cRbRetireConfirm')} checked={sure} onChange={setSure} />
      </GlassDialog>
    </View>
  );
}

// ---- 옮긴 뒤 할 일 ----

const VARIABLE = /^([A-Z][A-Z0-9_]*)=(.*)$/;

/** One checklist value as label/value rows: `NAME=value` lines name themselves, a URL by its last path part. */
export function valueRows(label: string, value: string): { label: string; value: string }[] {
  const parts = value.split('\n');
  if (parts.length === 1) return [{ label, value }];
  return parts.map((l) => {
    const m = VARIABLE.exec(l);
    if (m) return { label: m[1]!, value: m[2]! };
    return { label: l.split('?')[0]!.split('/').filter(Boolean).at(-1) ?? '', value: l };
  });
}

function Checklist({ items }: { items: Json[] }) {
  const { t } = useT();
  const api = useApi();
  const { run } = useRun();
  const [done, setDone] = useState<Record<string, boolean>>(() =>
    Object.fromEntries(items.map((i) => [str(i.id), i.done === true])),
  );
  const tick = async (itemId: string, v: boolean) => {
    setDone((d) => ({ ...d, [itemId]: v }));
    const ok = await run(() => tickDomainChecklist(api, itemId, v));
    if (ok === undefined) setDone((d) => ({ ...d, [itemId]: !v }));
  };
  return (
    <View style={s.block}>
      <Txt variant="label" color={light.inkSoft}>
        {t('cRbChecklistTitle')}
      </Txt>
      <Muted>{t('cRbChecklistHint')}</Muted>
      {items.map((i) => {
        const itemId = str(i.id);
        const label = CHECKLIST[itemId] ? t(CHECKLIST[itemId]!) : itemId;
        const value = str(i.value);
        return (
          <View key={itemId} style={s.check}>
            <CheckRow label={label} checked={done[itemId] === true} onChange={(v) => void tick(itemId, v)} />
            {value
              ? valueRows(label, value).map((r) => (
                  <View key={`${r.label}${r.value}`} style={s.copy}>
                    {r.label && r.label !== label ? <Muted>{r.label}</Muted> : null}
                    <Txt selectable>{r.value}</Txt>
                  </View>
                ))
              : null}
          </View>
        );
      })}
    </View>
  );
}

// ---- 직원용 주소 ----

function WorkHostSection({ edge, domain }: { edge: Json | null; domain: string }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const alive = useAlive();
  const refresh = useDomainsRefresh();
  const { queue, busy } = useJob();
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState(`work.${domain}`);
  const [invalid, setInvalid] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [splitQueued, setSplitQueued] = useState(false);
  const [status, setStatus] = useState<string | null>(null);
  const host = edge?.work_host ? str(edge.work_host) : null;
  const split = splitQueued || edge?.split === 'console' || edge?.split === 'all';

  const runJob = async (kind: 'workhost-set' | 'edge-split', arg: string) => {
    setStatus(null);
    const job = await queue(kind, arg, { done: 'cRbWorkRunning' });
    if (!job) return;
    if (kind === 'edge-split' && arg === 'console') {
      // The console moves to the work host: this page stops answering, so there is nothing to wait for here.
      setSplitQueued(true);
      return setStatus(t('cRbWorkSplitQueued'));
    }
    setWaiting(true);
    try {
      const end = await waitHostJob(api, job.id, { limitMs: MOVE_WAIT_MS, alive });
      if (!alive()) return;
      setEditing(false);
      if (end.state === 'ok') refresh();
      setStatus(
        end.state === 'ok'
          ? t('cRbWorkDone')
          : t('cRbDomainFailed', { reason: jobReason(t, end) ?? t('cRbDomainNoReason') }),
      );
    } catch (e) {
      if (alive()) toast(error(e));
    } finally {
      if (alive()) setWaiting(false);
    }
  };

  const set = () => {
    const h = typedWorkHost(text, domain);
    setInvalid(h === null);
    if (h) void runJob('workhost-set', h);
  };

  const off = busy || waiting;
  return (
    <View style={s.block}>
      <Txt variant="label" color={light.inkSoft}>
        {t('cRbWorkTitle')}
      </Txt>
      <Txt>{host === null ? t('cRbWorkNone', { domain }) : t('cRbWorkCurrent', { host })}</Txt>
      <Reveal show={host !== null}>
        <Muted>{split ? t('cRbWorkSplitOn') : t('cRbWorkSplitOff')}</Muted>
      </Reveal>
      <Reveal show={host === null && !editing}>
        <View style={s.row}>
          <SecondaryButton label={t('cRbKindWorkhostSet')} onPress={() => setEditing(true)} disabled={off} />
        </View>
      </Reveal>
      <Reveal show={host === null && editing}>
        <View style={s.block}>
          <LabeledField
            label={t('cRbWorkTitle')}
            value={text}
            onChangeText={setText}
            editable={!off}
            inputMode="url"
            autoCapitalize="none"
            autoCorrect={false}
            hint={invalid ? t('cRbWorkInvalid', { domain }) : undefined}
          />
          <View style={s.row}>
            <PrimaryButton compact label={t('save')} onPress={set} disabled={off} />
          </View>
        </View>
      </Reveal>
      <Reveal show={host !== null && split}>
        <View style={s.row}>
          <SecondaryButton
            label={t('cRbWorkUnsplit')}
            onPress={() => void runJob('edge-split', 'off')}
            disabled={off}
          />
          <TextButton label={t('cRbWorkOpen')} onPress={() => host && void Linking.openURL(`https://${host}/admin/`)} />
        </View>
      </Reveal>
      <Reveal show={host !== null && !split}>
        <View style={s.block}>
          <Muted>{t('cRbWorkSplitWarn')}</Muted>
          <View style={s.row}>
            <PrimaryButton
              compact
              label={t('cRbWorkSplit')}
              onPress={() => void runJob('edge-split', 'console')}
              disabled={off}
            />
            <TextButton label={t('cRbWorkClear')} onPress={() => void runJob('workhost-set', 'off')} disabled={off} />
          </View>
        </View>
      </Reveal>
      <Reveal show={status !== null}>{status ? <Txt color={light.inkSoft}>{status}</Txt> : null}</Reveal>
    </View>
  );
}

const s = StyleSheet.create({
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
  block: { gap: space.sm },
  alias: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  grow: { flex: 1, minWidth: 0 },
  check: { gap: space.xs },
  copy: { paddingLeft: space.xl, gap: 2 },
});
