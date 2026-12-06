// 쿠폰 · 콘텐츠 (x07, design v1.9): underline tabs 쿠폰 and 콘텐츠. 성장, 캠페인 and the funnel are not part of V1.
// 쿠폰 lists the coupon kinds; a kind is given at sign-up, after a review, from a banner or by hand (x07a).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminServices,
  couponKinds,
  createCouponKind,
  updateCouponKind,
  useApi,
  type CouponKind,
  type CouponKindInput,
  type CouponMoment,
} from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, Txt, light, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { DialogScroll, LabeledField, Loaded, Muted, Screen, toInt, ToggleRow, useAdmin, useRun } from '../kit';
import { ContentList, monthDay } from './content';
import { Table, Tabs, Td, Tr } from './table';

/** Phones one per line (commas also split), digits only, each once. */
export function parsePhones(text: string): string[] {
  return [
    ...new Set(
      text
        .split(/[\n,]/)
        .map(phoneDigits)
        .filter((p) => p !== ''),
    ),
  ];
}

export interface CouponForm {
  name: string;
  amount: string;
  service: string;
  moment: CouponMoment;
  /** 쓸 수 있는 기한: a day (2027-01-31), a number of days from the giving (60), or empty (14 days). */
  until: string;
  active: boolean;
  phones: string;
  all: boolean;
}

/** The drawn order of 주는 때 (x07a). */
export const MOMENTS: { key: CouponMoment; label: MessageKey }[] = [
  { key: 'signup', label: 'v9MomentSignup' },
  { key: 'review', label: 'v9MomentReview' },
  { key: 'banner', label: 'v9MomentBanner' },
  { key: 'manual', label: 'v9MomentManual' },
];

/** Body of the coupon kind save; null when the name, amount or 기한 is not valid. Recipients only for 직접 주기. */
export function couponBody(f: CouponForm): CouponKindInput | null {
  const amount = toInt(f.amount);
  const until = f.until.trim();
  const day = /^\d{4}-\d{2}-\d{2}$/.test(until) ? until : null;
  const days = /^\d+$/.test(until) ? Number(until) : null;
  if (
    f.name.trim() === '' ||
    amount === null ||
    amount <= 0 ||
    (until !== '' && day === null && (days === null || days < 1))
  ) {
    return null;
  }
  const manual = f.moment === 'manual';
  return {
    name: f.name.trim(),
    amount,
    service_code: f.service || null,
    moment: f.moment,
    expires_on: day,
    valid_days: days,
    active: f.active,
    phones: manual && !f.all ? parsePhones(f.phones) : [],
    all_customers: manual && f.all,
  };
}

const EMPTY: CouponForm = {
  name: '',
  amount: '',
  service: '',
  moment: 'signup',
  until: '',
  active: true,
  phones: '',
  all: false,
};

/** A row's values in the dialog (x07a opened from a row: values filled, the title is the coupon name). */
export function formOf(k: CouponKind): CouponForm {
  return {
    ...EMPTY,
    name: k.name,
    amount: String(k.amount),
    service: k.service_code ?? '',
    moment: k.moment,
    until: k.expires_on ?? (k.valid_days === null ? '' : String(k.valid_days)),
    active: k.active,
  };
}

/** 기한 as the table shows it: "12월 31일", "받은 날부터 60일", or "—" for a kind that is off. */
export function untilText(t: T, lang: string, k: CouponKind): string {
  if (!k.active) return '—';
  if (k.expires_on) return monthDay(k.expires_on, lang);
  return t('v9UntilDays', { n: k.valid_days ?? DEFAULT_DAYS });
}

/** Coupon lifetime when a kind names no 기한 (the server's COUPON_LIFETIME_DAYS). */
const DEFAULT_DAYS = 14;

export default function MarketingScreen() {
  const { t } = useT();
  const [tab, setTab] = useState<'coupon' | 'content'>('coupon');
  return (
    <Screen max={1100}>
      <Tabs
        tabs={[
          { key: 'coupon', label: t('v9TabCoupons') },
          { key: 'content', label: t('cContent') },
        ]}
        value={tab}
        onChange={setTab}
      />
      {tab === 'coupon' ? <Coupons /> : <ContentList />}
    </Screen>
  );
}

/** 쿠폰 tab (x07): the coupon kinds with 할인 · 주는 때 · 기한 · 쓴 수 / 준 수; 새 쿠폰 and each row open x07a. */
function Coupons() {
  const { t, won, lang } = useT();
  const kinds = useAdmin(['coupon-kinds'], couponKinds);
  const [open, setOpen] = useState<CouponKind | 'new' | null>(null);
  const held = useHeld(open);
  return (
    <>
      <View style={s.end}>
        <PrimaryButton compact label={`+ ${t('v9NewCoupon')}`} onPress={() => setOpen('new')} />
      </View>
      <Loaded query={kinds}>
        {(rows) =>
          rows.length === 0 ? (
            <Muted>{t('v9NoCoupons')}</Muted>
          ) : (
            <Table>
              <Tr head>
                <Td head flex={2}>
                  {t('v9ColCoupon')}
                </Td>
                <Td head>{t('v9ColDiscount')}</Td>
                <Td head>{t('v9CouponGiveWhen')}</Td>
                <Td head>{t('v9ColUntil')}</Td>
                <Td head>{t('v9ColUsedGiven')}</Td>
              </Tr>
              {rows.map((k) => (
                <Tr key={k.id} faded={!k.active} label={k.name} onPress={() => setOpen(k)}>
                  <Td flex={2} strong>
                    {k.name}
                  </Td>
                  <Td>{won(k.amount)}</Td>
                  <Td muted>
                    {k.active
                      ? t(MOMENTS.find((m) => m.key === k.moment)?.label ?? 'v9MomentManual')
                      : t('v9CouponOffState')}
                  </Td>
                  <Td muted>{untilText(t, lang, k)}</Td>
                  {/* Older servers and new kinds may leave the counts out: they read as 0, never "undefined". */}
                  <Td muted>{`${k.used ?? 0} / ${k.given ?? 0}`}</Td>
                </Tr>
              ))}
            </Table>
          )
        }
      </Loaded>
      <Muted>{t('v9CouponNote')}</Muted>
      {held ? (
        <CouponDialog
          key={held === 'new' ? 'new' : held.id}
          visible={open !== null}
          kind={held === 'new' ? null : held}
          onClose={() => setOpen(null)}
        />
      ) : null}
    </>
  );
}

function CouponDialog({ visible, kind, onClose }: { visible: boolean; kind: CouponKind | null; onClose: () => void }) {
  const { t, service } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const services = useAdmin(['services'], adminServices);
  const [f, setF] = useState<CouponForm>(() => (kind ? formOf(kind) : EMPTY));
  const set = (patch: Partial<CouponForm>) => setF({ ...f, ...patch });
  const save = async () => {
    const body = couponBody(f);
    if (!body) return toast(t('cInvalidValue'));
    const res = await run(() => (kind ? updateCouponKind(api, kind.id, body) : createCouponKind(api, body)), {
      done: 'cSaved',
    });
    if (res) {
      if (res.issued > 0) toast(t('cIssued', { n: res.issued }));
      onClose();
    }
  };
  return (
    <GlassDialog
      visible={visible}
      title={kind ? kind.name : t('v9NewCoupon')}
      confirmLabel={kind ? t('save') : t('v9Create')}
      cancelLabel={t('cancel')}
      busy={busy}
      onConfirm={() => void save()}
      onCancel={onClose}
    >
      <DialogScroll>
        <LabeledField label={t('v9CouponName')} value={f.name} onChangeText={(name) => set({ name })} />
        <LabeledField
          label={t('v9CouponAmount')}
          value={f.amount}
          onChangeText={(amount) => set({ amount })}
          keyboardType="number-pad"
        />
        <LabeledField
          label={t('v9CouponUntil')}
          hint={t('v9CouponUntilHint')}
          value={f.until}
          onChangeText={(until) => set({ until })}
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('v9CouponGiveWhen')}
        </Txt>
        <FilterChips
          inset={0}
          wrap
          options={MOMENTS.map((m) => ({ key: m.key, label: t(m.label) }))}
          value={f.moment}
          onChange={(moment) => set({ moment })}
        />
        {f.moment === 'manual' ? (
          <>
            <ToggleRow label={t('cAllCustomers')} value={f.all} onChange={(all) => set({ all })} />
            {f.all ? null : (
              <LabeledField
                label={t('cCouponPhones')}
                value={f.phones}
                onChangeText={(phones) => set({ phones })}
                multiline
                keyboardType="phone-pad"
              />
            )}
          </>
        ) : null}
        <Txt variant="label" color={light.inkSoft}>
          {t('v9CouponServices')}
        </Txt>
        <FilterChips
          inset={0}
          wrap
          options={[
            { key: '', label: t('v9AllServices') },
            ...(services.data ?? []).map((sv) => ({ key: sv.code, label: service(sv.code) })),
          ]}
          value={f.service}
          onChange={(code) => set({ service: code })}
        />
        {kind ? (
          <ToggleRow label={t('v9CouponGiving')} value={f.active} onChange={(active) => set({ active })} />
        ) : null}
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({ end: { alignSelf: 'flex-end' } });
