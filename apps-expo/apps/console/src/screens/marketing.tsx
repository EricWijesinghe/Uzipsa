// 쿠폰 · 콘텐츠: 쿠폰 발급 (V1 pays in full with a coupon, so this is P0) and every content kind.
// 성장, 캠페인 and the funnel are not part of V1.

import { useState } from 'react';
import { View } from 'react-native';

import { adminServices, issueCoupons, useApi } from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Screen, toInt, ToggleRow, useAdmin, useRun, useWide } from '../kit';
import { ContentList } from './content';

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
    <View style={{ flex: 1 }}>
      <FilterChips
        options={[
          { key: 'coupon', label: t('cIssueCoupon') },
          { key: 'content', label: t('cContent') },
        ]}
        value={tab}
        onChange={setTab}
      />
      {tab === 'coupon' ? <CouponIssue /> : <ContentList />}
    </View>
  );
}

function CouponIssue() {
  const { t, service } = useT();
  const wide = useWide();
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
      setF(EMPTY);
    }
  };
  return (
    <Screen>
      <Card title={t('cIssueCoupon')}>
        <LabeledField label={t('cCouponName')} value={f.name} onChangeText={(name) => set({ name })} />
        <LabeledField
          label={t('cAmount')}
          value={f.amount}
          onChangeText={(amount) => set({ amount })}
          keyboardType="number-pad"
        />
        <FilterChips
          inset={0}
          wrap={wide}
          options={[
            { key: '', label: t('couponAnyService') },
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
        <PrimaryButton compact label={t('cIssueCoupon')} onPress={() => void issue()} busy={busy} />
      </Card>
    </Screen>
  );
}
