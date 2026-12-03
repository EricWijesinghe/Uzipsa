// 쿠폰 · 콘텐츠 (x07, design v1.9): underline tabs 쿠폰 and 콘텐츠. 성장, 캠페인 and the funnel are not part of V1.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminServices, issueCoupons, useApi } from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, Txt, light, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { DialogScroll, LabeledField, Muted, Screen, toInt, ToggleRow, useAdmin, useRun } from '../kit';
import { ContentList } from './content';
import { Tabs } from './table';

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
  phones: string;
  all: boolean;
}

/** Body of `POST /admin/coupons`; null when the name, amount or recipients are missing. */
export function couponBody(f: CouponForm) {
  const amount = toInt(f.amount);
  const phones = f.all ? [] : parsePhones(f.phones);
  if (f.name.trim() === '' || amount === null || amount <= 0 || (!f.all && phones.length === 0)) return null;
  return { name: f.name.trim(), amount, service_code: f.service || null, phones, all_customers: f.all };
}

const EMPTY: CouponForm = { name: '', amount: '', service: '', phones: '', all: false };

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

/**
 * 쿠폰 tab (x07): 새 쿠폰 opens the coupon dialog (x07a). The server keeps no coupon list yet, so the drawn table of
 * coupons with their 주는 때 and counts is not here; the dialog gives the coupon straight to customers (직접 주기).
 */
function Coupons() {
  const { t } = useT();
  const [open, setOpen] = useState(false);
  const held = useHeld(open || null);
  return (
    <>
      <View style={s.end}>
        <PrimaryButton compact label={`+ ${t('v9NewCoupon')}`} onPress={() => setOpen(true)} />
      </View>
      <Muted>{t('v9CouponNote')}</Muted>
      {held ? <CouponDialog visible={open} onClose={() => setOpen(false)} /> : null}
    </>
  );
}

function CouponDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const { t, service } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const services = useAdmin(['services'], adminServices);
  const [f, setF] = useState<CouponForm>(EMPTY);
  const set = (patch: Partial<CouponForm>) => setF({ ...f, ...patch });
  const issue = async () => {
    const body = couponBody(f);
    if (!body) return toast(t('cInvalidValue'));
    const res = await run(() => issueCoupons(api, body));
    if (res) {
      toast(t('cIssued', { n: res.issued }));
      onClose();
    }
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('v9NewCoupon')}
      confirmLabel={t('v9Create')}
      cancelLabel={t('cancel')}
      busy={busy}
      onConfirm={() => void issue()}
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
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({ end: { alignSelf: 'flex-end' } });
