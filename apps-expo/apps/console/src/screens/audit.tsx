// 활동 기록: who did what and when, newest first; filters by period, who and what. Records cannot be deleted.
// A row opens its details (action code, target, recorded data).

import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { auditLog, type Json } from '@uzipsa/api';
import { addDays, seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { EmptyState, FilterChips, Txt, light, space, MIN_TOUCH } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, Loaded, MoreButton, Muted, Screen, str, useAdminPages } from '../kit';

export type AuditPeriod = 'today' | 'week' | 'month' | 'all';
const BACK: Record<AuditPeriod, number> = { today: 0, week: 6, month: 29, all: -1 };

/** Both ends are Seoul days, inclusive; `all` sends neither. */
export function periodQuery(p: AuditPeriod, now: Date = new Date()): { from?: string; to?: string } {
  const back = BACK[p];
  if (back < 0) return {};
  const today = seoulDate(now);
  return { from: addDays(today, -back), to: today };
}

/** "2026.11.26 14:05" / "Nov 26, 2026, 2:05 PM" in Seoul time; the raw text when it does not parse. */
export function auditStamp(iso: string, lang: 'ko' | 'en' = 'ko'): string {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return iso;
  const seoul = ms + 9 * 3_600_000;
  if (lang === 'en') {
    return new Intl.DateTimeFormat('en-US', {
      month: 'short',
      day: 'numeric',
      year: 'numeric',
      hour: 'numeric',
      minute: '2-digit',
      timeZone: 'UTC',
    }).format(seoul);
  }
  const k = new Date(seoul).toISOString();
  return `${k.slice(0, 4)}.${k.slice(5, 7)}.${k.slice(8, 10)} ${k.slice(11, 16)}`;
}

const ACTIONS: Record<string, MessageKey> = {
  'case.refund': 'audActCaseRefund',
  'case.update': 'audActCaseUpdate',
  'points.adjust': 'audActPointsAdjust',
  'customer.pii_view': 'audActPiiView',
  'customer.pii_list': 'audActPiiList',
  'staff.create': 'audActStaffCreate',
  'staff.active': 'audActStaffActive',
  'settlement.hold': 'audActSettlementHold',
  'service.update': 'audActServiceUpdate',
};

/** Plain words for an action code; unknown codes read as "other" (the code stays in the details). */
export const actionLabel = (t: T, action: string) => t(ACTIONS[action] ?? 'audOtherAction');

const ROLES: Record<string, MessageKey> = {
  staff: 'audRoleStaff',
  customer: 'audRoleCustomer',
  pro: 'audRolePro',
  system: 'audRoleSystem',
};
/** V1 categories (no partner settlements, points or cases). */
const CATEGORIES: Record<string, MessageKey> = {
  'booking.': 'audCatBooking',
  'customer.': 'audCatCustomer',
  'staff.': 'audCatStaff',
  'service.': 'audCatService',
};

export const actorName = (t: T, row: Json) =>
  str(row.actor_name) || (row.actor_role === 'system' ? t('audRoleSystem') : t('audUnknownActor'));

export default function AuditScreen() {
  const { t, lang } = useT();
  const [period, setPeriod] = useState<AuditPeriod>('week');
  const [role, setRole] = useState('');
  const [prefix, setPrefix] = useState('');
  const [open, setOpen] = useState<Json | null>(null);
  const query = { ...periodQuery(period), actor_role: role || undefined, action: prefix || undefined };
  const pages = useAdminPages(['audit', query], (api, cursor) => auditLog(api, { ...query, cursor }));
  return (
    <Screen>
      <Muted>{t('audIntro')}</Muted>
      <FilterChips
        inset={0}
        options={(['today', 'week', 'month', 'all'] as AuditPeriod[]).map((p) => ({
          key: p,
          label: t(
            ({ today: 'audPeriodToday', week: 'audPeriod7', month: 'audPeriod30', all: 'audPeriodAll' } as const)[p],
          ),
        }))}
        value={period}
        onChange={setPeriod}
      />
      <FilterChips
        inset={0}
        options={[
          { key: '', label: `${t('audFilterWho')}: ${t('audWhoAll')}` },
          ...Object.entries(ROLES).map(([k, v]) => ({ key: k, label: `${t('audFilterWho')}: ${t(v)}` })),
        ]}
        value={role}
        onChange={setRole}
      />
      <FilterChips
        inset={0}
        options={[
          { key: '', label: `${t('audFilterWhat')}: ${t('audWhatAll')}` },
          ...Object.entries(CATEGORIES).map(([k, v]) => ({ key: k, label: `${t('audFilterWhat')}: ${t(v)}` })),
        ]}
        value={prefix}
        onChange={setPrefix}
      />
      <Loaded query={pages}>
        {() =>
          pages.rows.length === 0 ? (
            <EmptyState message={t('audEmpty')} />
          ) : (
            <Card>
              {pages.rows.map((row, i) => (
                <Pressable key={str(row.id) || i} accessibilityRole="button" onPress={() => setOpen(row)} style={s.row}>
                  <Txt weight="600">{actionLabel(t, str(row.action))}</Txt>
                  <Muted>{`${actorName(t, row)} · ${auditStamp(str(row.created_at), lang)}`}</Muted>
                </Pressable>
              ))}
              <MoreButton pages={pages} />
            </Card>
          )
        }
      </Loaded>
      <GlassDialog
        visible={open !== null}
        title={t('audDetailTitle')}
        confirmLabel={t('audClose')}
        cancelLabel={t('audClose')}
        onConfirm={() => setOpen(null)}
        onCancel={() => setOpen(null)}
      >
        {open ? (
          <View style={s.detail}>
            <Txt weight="700">{actionLabel(t, str(open.action))}</Txt>
            <Txt>{`${t('audActionCode')}: ${str(open.action)}`}</Txt>
            <Txt>{`${t('audTarget')}: ${str(open.target)}`}</Txt>
            <Txt selectable color={light.inkSoft}>
              {str(open.data_text) || t('audNoDetail')}
            </Txt>
          </View>
        ) : null}
      </GlassDialog>
    </Screen>
  );
}

const s = StyleSheet.create({
  row: {
    gap: space.xs,
    minHeight: MIN_TOUCH,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  detail: { gap: space.xs },
});
