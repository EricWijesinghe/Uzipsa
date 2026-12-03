// 결제 요청 (k04): the customer's answers and the automatic estimate (question services only), visit day
// (today .. +180) and hour (the owner's visit hours from GET /v1/config, 7–20 by default), final price and a note of up
// to 300 characters. A price far from the estimate needs an admin's second confirm; any other refusal (a full slot)
// shows inside the window.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRef, useState, type ComponentRef } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { getConfig, isApiError, sendPaymentRequest, useApi, useSession, type AdminBookingDetail } from '@uzipsa/api';
import {
  addDays,
  dateLabel,
  hourLabel,
  paymentRequestDefaults,
  paymentRequestErrors,
  seoulDate,
  shiftMonth,
  PAY_REQUEST_HOURS,
  PAY_REQUEST_MAX_DAYS,
  PAY_REQUEST_NOTE_MAX,
  visitHours,
  visitHoursFrom,
  type PaymentRequestInput,
  type VisitHours,
} from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { MonthCalendar, Txt, light, radii, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { LabeledField, str, toInt, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { DropMenu } from './drop-menu';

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

/** The owner's hours to pay after a request (`payment_request_hours`), 48 when missing. */
export const payWithinHours = (booking: unknown) => {
  const h = (booking as { payment_request_hours?: unknown } | null | undefined)?.payment_request_hours;
  return Number.isInteger(h) && (h as number) > 0 ? (h as number) : PAY_REQUEST_HOURS;
};

/** Waits for the owner's visit hours (public config, readable by consultants too); defaults if it cannot be read. */
export function PaymentRequestDialog(props: DialogProps) {
  const config = useAdmin(['publicConfig'], getConfig);
  if (config.isPending) return null;
  return (
    <RequestForm
      {...props}
      hours={visitHoursFrom(config.data?.booking)}
      payHours={payWithinHours(config.data?.booking)}
    />
  );
}

function RequestForm({
  visible,
  detail,
  onClose,
  hours,
  payHours,
}: DialogProps & { hours: VisitHours; payHours: number }) {
  const { t, won, lang, monthTitle, error } = useT();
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
  const [refused, setRefused] = useState<string | null>(null);
  const [hourMenu, setHourMenu] = useState(false);
  const hourField = useRef<ComponentRef<typeof Pressable>>(null);
  const today = seoulDate();
  const last = addDays(today, PAY_REQUEST_MAX_DAYS);
  const input = { ...form, final_price: toInt(priceText) };
  const errors = paymentRequestErrors(input, undefined, hours);

  const send = async (override: boolean) => {
    setTried(true);
    setRefused(null);
    if (errors.length > 0) return;
    const sent = await run(() => sendPaymentRequest(api, b.id, input, override), {
      done: 'cPayRequestSentCard',
      failure: (e) => {
        if (isApiError(e, 'quote_override_required') && isAdmin(role)) {
          setConfirm(true);
          return '';
        }
        // Inside the window (a full slot, a consultant's price too far from the estimate): fixed there and sent again.
        setRefused(isApiError(e, 'quote_override_required') ? t('cQuoteNeedsAdmin') : error(e));
        return '';
      },
    });
    if (sent !== undefined) onClose();
  };

  const answers = factLines(b.answers);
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
          <Txt variant="small" color={light.inkMuted}>
            {t('cPayRequestBody', { hours: payHours })}
          </Txt>
          {/* Question services (입주·이사·집 전체) only: a plain service has no answers to show. */}
          {answers.length > 0 ? (
            <View style={s.answers}>
              <Txt variant="small" color={light.inkMuted}>
                {t('cAnswers')}
              </Txt>
              {answers.map(([k, v]) => (
                <Fact key={k} label={k} value={v} />
              ))}
              {b.estimate != null ? (
                <Fact label={t('estimate')} value={won(b.estimate)} strong note={t('cAutoCalc')} />
              ) : null}
            </View>
          ) : null}
          <View style={s.pair}>
            <View style={s.half}>
              <Txt variant="label" color={light.inkSoft}>
                {t('cVisitDatePick')}
              </Txt>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={`${t('cVisitDatePick')} ${dateLabel(form.visit_date, lang)}`}
                accessibilityState={{ expanded: picking }}
                onPress={() => setPicking(!picking)}
                style={[s.box, picking ? s.focus : null]}
              >
                <Txt style={s.boxText}>{dateLabel(form.visit_date, lang)}</Txt>
                <MaterialIcons name="calendar-today" size={20} color={light.inkMuted} />
              </Pressable>
            </View>
            <View style={s.half}>
              <Txt variant="label" color={light.inkSoft}>
                {t('cVisitHourRange', { start: hours.start, end: hours.end })}
              </Txt>
              <Pressable
                ref={hourField}
                accessibilityRole="button"
                accessibilityLabel={`${t('quoteVisit')} ${hourLabel(form.start_hour, lang)}`}
                accessibilityState={{ expanded: hourMenu }}
                onPress={() => setHourMenu(true)}
                style={[s.box, hourMenu ? s.focus : null]}
              >
                <Txt style={s.boxText}>{hourLabel(form.start_hour, lang)}</Txt>
                <MaterialIcons name="expand-more" size={20} color={light.inkMuted} />
              </Pressable>
            </View>
          </View>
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
              isDisabled={(date) => date < today || date > last}
              onSelect={(date) => {
                if (date < today || date > last) return;
                setForm({ ...form, visit_date: date });
                setPicking(false);
              }}
              onMonth={(by) => setMonth(shiftMonth(month.year, month.month, by))}
            />
          ) : null}
          {shown('visit_date') ? <Txt color={light.danger}>{t('cPayRequestBadDate')}</Txt> : null}
          <LabeledField
            label={t('cPayFinalPrice')}
            hint={t('cCouponAtPay')}
            value={priceText}
            onChangeText={setPriceText}
            keyboardType="number-pad"
            inputMode="numeric"
            style={s.price}
          />
          {shown('final_price') ? <Txt color={light.danger}>{t('cInvalidValue')}</Txt> : null}
          <LabeledField
            label={t('cQuoteNote')}
            value={form.note}
            onChangeText={(note) => setForm({ ...form, note })}
            maxLength={PAY_REQUEST_NOTE_MAX}
            multiline
            style={s.note}
          />
          <Txt variant="small" color={light.inkMuted} style={s.count}>
            {`${form.note.length} / ${PAY_REQUEST_NOTE_MAX}`}
          </Txt>
          {refused ? (
            <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
              {refused}
            </Txt>
          ) : null}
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
      <DropMenu
        visible={visible && hourMenu}
        anchor={hourField}
        options={visitHours(hours).map((h) => ({ key: String(h), label: hourLabel(h, lang) }))}
        value={String(form.start_hour)}
        onPick={(h) => {
          setForm({ ...form, start_hour: Number(h) });
          setHourMenu(false);
        }}
        onClose={() => setHourMenu(false)}
        closeLabel={t('close')}
      />
    </>
  );
}

/** Answer line: 96 wide name, the value, and an optional muted note after it. */
function Fact({
  label,
  value,
  strong = false,
  note,
}: {
  label: string;
  value: string;
  strong?: boolean;
  note?: string;
}) {
  return (
    <View style={s.fact}>
      <Txt variant="small" color={light.inkMuted} style={s.factLabel}>
        {label}
      </Txt>
      <View style={s.factValue}>
        <Txt weight={strong ? '700' : '400'}>{value}</Txt>
        {note ? (
          <Txt variant="small" color={light.inkMuted}>
            {note}
          </Txt>
        ) : null}
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  scroll: { maxHeight: 560 },
  body: { gap: 14 },
  answers: {
    gap: 6,
    paddingVertical: space.md,
    borderTopWidth: 1,
    borderBottomWidth: 1,
    borderColor: light.line,
  },
  fact: { flexDirection: 'row', gap: space.md },
  factLabel: { width: 96, lineHeight: 22 },
  factValue: { flex: 1, flexDirection: 'row', alignItems: 'baseline', gap: space.sm },
  pair: { flexDirection: 'row', gap: space.md },
  half: { flex: 1, gap: space.xs },
  box: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    minHeight: 56,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    borderWidth: 1.5,
    borderColor: 'transparent',
    backgroundColor: light.surfaceHigh,
  },
  focus: { borderColor: light.fill },
  boxText: { fontSize: 16 },
  price: { fontWeight: '700' },
  note: { minHeight: 72 },
  count: { textAlign: 'right', marginTop: -10 },
});
