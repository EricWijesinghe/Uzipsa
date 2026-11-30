// 결제 요청 (k04): the customer's answers and the automatic estimate, visit day (today .. +180) and hour (the owner's
// visit hours from GET /v1/config, 7–20 by default),
// final price and a note of up to 300 characters. A price far from the estimate needs an admin's second confirm.

import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { getConfig, isApiError, sendPaymentRequest, useApi, useSession, type AdminBookingDetail } from '@uzipsa/api';
import {
  addDays,
  dateLabel,
  hourLabel,
  paymentRequestDefaults,
  paymentRequestErrors,
  seoulDate,
  shiftMonth,
  PAY_REQUEST_MAX_DAYS,
  PAY_REQUEST_NOTE_MAX,
  visitHours,
  visitHoursFrom,
  type PaymentRequestInput,
  type VisitHours,
} from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { FilterChips, InfoRow, MonthCalendar, SecondaryButton, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { LabeledField, str, toInt, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';

/** "1.8": how many times the estimate the price is, for the admin's confirm. */
export const overrideRatio = (price: number, estimate: number) => (estimate > 0 ? (price / estimate).toFixed(1) : '-');

/** Flat `key: value` lines of a JSON object (customer answers, estimate breakdown). */
export const factLines = (o: unknown): [string, string][] =>
  o && typeof o === 'object'
    ? Object.entries(o as Record<string, unknown>).map(([k, v]) => [
        k,
        typeof v === 'object' ? JSON.stringify(v) : str(v),
      ])
    : [];

interface DialogProps {
  visible: boolean;
  detail: AdminBookingDetail;
  onClose: () => void;
}

/** Waits for the owner's visit hours (public config, readable by consultants too); defaults if it cannot be read. */
export function PaymentRequestDialog(props: DialogProps) {
  const config = useAdmin(['publicConfig'], getConfig);
  if (config.isPending) return null;
  return <RequestForm {...props} hours={visitHoursFrom(config.data?.booking)} />;
}

function RequestForm({ visible, detail, onClose, hours }: DialogProps & { hours: VisitHours }) {
  const { t, won, lang, monthTitle } = useT();
  const api = useApi();
  const { role } = useSession();
  const { run, busy } = useRun();
  const b = detail.booking;
  const [form, setForm] = useState<PaymentRequestInput>(() => paymentRequestDefaults(b, undefined, hours));
  const [priceText, setPriceText] = useState(form.final_price == null ? '' : String(form.final_price));
  const [picking, setPicking] = useState(false);
  const [month, setMonth] = useState(() => ({
    year: Number(form.visit_date.slice(0, 4)),
    month: Number(form.visit_date.slice(5, 7)),
  }));
  const [confirm, setConfirm] = useState(false);
  const [tried, setTried] = useState(false);
  const today = seoulDate();
  const last = addDays(today, PAY_REQUEST_MAX_DAYS);
  const input = { ...form, final_price: toInt(priceText) };
  const errors = paymentRequestErrors(input, undefined, hours);

  const send = async (override: boolean) => {
    setTried(true);
    if (errors.length > 0) return;
    const sent = await run(() => sendPaymentRequest(api, b.id, input, override), {
      done: 'cPayRequestSent',
      failure: (e) => {
        if (!isApiError(e, 'quote_override_required')) return null;
        if (!isAdmin(role)) return t('cQuoteNeedsAdmin');
        setConfirm(true);
        return '';
      },
    });
    if (sent !== undefined) onClose();
  };

  const answers = factLines(b.answers);
  const breakdown = factLines(detail.estimate_breakdown);
  const shown = (field: (typeof errors)[number]) => tried && errors.includes(field);

  return (
    <>
      <GlassDialog
        visible={visible}
        title={t('cPayRequestTitle')}
        confirmLabel={t('cSendQuote')}
        cancelLabel={t('cancel')}
        onConfirm={() => void send(false)}
        onCancel={onClose}
        busy={busy}
      >
        <ScrollView style={s.scroll} contentContainerStyle={s.body}>
          {answers.length > 0 ? (
            <View>
              <Txt variant="label" color={light.inkSoft}>
                {t('cAnswers')}
              </Txt>
              {answers.map(([k, v]) => (
                <InfoRow key={k} label={k} value={v} />
              ))}
            </View>
          ) : null}
          {b.estimate != null ? (
            <View>
              <InfoRow label={t('estimate')} value={won(b.estimate)} strong />
              {breakdown.map(([k, v]) => (
                <InfoRow key={k} label={k} value={v} />
              ))}
            </View>
          ) : null}
          <Txt variant="label" color={light.inkSoft}>
            {t('cVisitDatePick')}
          </Txt>
          <SecondaryButton label={dateLabel(form.visit_date, lang)} onPress={() => setPicking(!picking)} />
          {picking ? (
            <MonthCalendar
              year={month.year}
              month={month.month}
              today={today}
              selected={form.visit_date}
              lang={lang}
              labels={{
                title: monthTitle(month.year, month.month),
                prev: t('calPrevMonth'),
                next: t('calNextMonth'),
                count: (date) => dateLabel(date, lang),
              }}
              onSelect={(date) => {
                if (date < today || date > last) return;
                setForm({ ...form, visit_date: date });
                setPicking(false);
              }}
              onMonth={(by) => setMonth(shiftMonth(month.year, month.month, by))}
            />
          ) : null}
          {shown('visit_date') ? <Txt color={light.danger}>{t('cPayRequestBadDate')}</Txt> : null}
          <Txt variant="label" color={light.inkSoft}>
            {t('quoteVisit')}
          </Txt>
          <FilterChips
            inset={0}
            options={visitHours(hours).map((h) => ({ key: String(h), label: hourLabel(h, lang) }))}
            value={String(form.start_hour)}
            onChange={(h) => setForm({ ...form, start_hour: Number(h) })}
          />
          <LabeledField
            label={t('cFinalPrice')}
            value={priceText}
            onChangeText={setPriceText}
            keyboardType="number-pad"
            inputMode="numeric"
          />
          {shown('final_price') ? <Txt color={light.danger}>{t('cInvalidValue')}</Txt> : null}
          <LabeledField
            label={t('cQuoteNote')}
            value={form.note}
            onChangeText={(note) => setForm({ ...form, note })}
            maxLength={PAY_REQUEST_NOTE_MAX}
            multiline
            hint={`${form.note.length} / ${PAY_REQUEST_NOTE_MAX}`}
          />
        </ScrollView>
      </GlassDialog>
      <GlassDialog
        visible={visible && confirm}
        title={t('cQuoteOverride')}
        body={t('cQuoteOverrideBody', {
          price: won(input.final_price ?? 0),
          estimate: won(b.estimate ?? 0),
          ratio: overrideRatio(input.final_price ?? 0, b.estimate ?? 0),
        })}
        confirmLabel={t('cSendQuote')}
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setConfirm(false)}
        onConfirm={() => {
          setConfirm(false);
          void send(true);
        }}
      />
    </>
  );
}

const s = StyleSheet.create({
  scroll: { maxHeight: 560 },
  body: { gap: space.sm },
});
