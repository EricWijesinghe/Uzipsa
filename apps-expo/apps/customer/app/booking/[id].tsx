import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState, type ComponentProps, type ReactNode } from 'react';
import { Linking, Pressable, RefreshControl, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { getBrand, listMessages, queryKeys, saveNotes, useApi, type Booking } from '@uzipsa/api';
import { dateLabel, isActive, seoulDate, serviceIcon, v1Stage } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import {
  Field,
  Icon,
  MIN_TOUCH,
  PrimaryButton,
  SecondaryButton,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';

import { useBooking, useServices } from '../../src/api';
import { BookingIntake, BookingTimeline } from '../../src/booking-extras';
import { useCancel } from '../../src/cancel';
import { useOpenChat } from '../../src/chat';
import { addressLine, hourRange, monthDay } from '../../src/flow';
import { BackHeader } from '../../src/header';
import { STAR } from '../../src/review-parts';
import { useReview } from '../../src/review';
import { Loading, StageChip } from '../../src/screen';

const NOTE_MAX = 300;
const HOUR_MINUTES = 60;
const TOOLS: readonly MessageKey[] = [
  'tool_vacuum',
  'tool_trash',
  'tool_mop',
  'tool_cloth',
  'tool_gloves',
  'tool_sponge',
  'tool_spray',
];
/** Chat lines that say why a booking closed (c24, c24a). */
const CLOSING = new Set(['pay_request_expired', 'request_expired', 'booking_cancelled', 'status_changed']);
// shortcut: ticked tools live for the app session only; store them on the booking if customers ask to keep them.
const ticked = new Map<string, Set<string>>();

/**
 * 예약 상세 after payment (c20 결제 완료, c22 서비스 완료, c24a 취소): service picture with the status, the visit, the
 * two steps, the tools to prepare, address, amount and visit notes, emergency numbers, the review line once done, and
 * at the bottom 예약 취소 / 상담 열기 (paid) or 상담 열기 / 다시 신청하기 (cancelled). No reschedule in Version 1.
 */
export default function BookingDetail() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t } = useT();
  const booking = useBooking(id);
  const b = booking.data;
  return (
    <SafeAreaView style={s.screen}>
      <BackHeader title={t('detailTitle')} />
      {b ? (
        <Detail b={b} refreshing={booking.isRefetching} onRefresh={() => void booking.refetch()} />
      ) : (
        <Loading error={booking.error} onRetry={() => void booking.refetch()} />
      )}
    </SafeAreaView>
  );
}

function Detail({ b, refreshing, onRefresh }: { b: Booking; refreshing: boolean; onRefresh: () => void }) {
  const { t, lang, won, service } = useT();
  const api = useApi();
  const router = useRouter();
  const sv = useServices().data?.find((x) => x.code === b.service_code);
  const needsPrep = sv?.needs_preparation;
  const support = useQuery({ queryKey: ['brand'], queryFn: () => getBrand(api) }).data?.support_phone;
  const openChat = useOpenChat();
  const cancel = useCancel(b.id, () => router.navigate('/bookings'), b.discount ?? 0);
  const review = useReview(b.id);
  const stage = v1Stage(b);
  const cancelled = stage === 'cancelled';
  const paid = b.paid_amount ?? (stage === 'paid' || stage === 'done' ? b.deposit : null);
  const minutes = typeof b.minutes === 'number' ? b.minutes : null;
  const chat = () => void openChat(b.service_code, b.id, b.thread_id);
  const phone = typeof support === 'string' && support.trim() !== '' ? support.trim() : null;
  const footer = cancelled ? (
    <>
      <SecondaryButton label={t('bkOpenChat')} onPress={chat} />
      <View style={s.grow}>
        <PrimaryButton label={t('bkRequestAgain')} onPress={() => router.push(`/service/${b.service_code}`)} />
      </View>
    </>
  ) : stage === 'paid' ? (
    <>
      <TextButton
        label={t('cancelBooking')}
        color={light.danger}
        onPress={() => void cancel.open()}
        disabled={cancel.busy}
      />
      <View style={s.grow}>
        <SecondaryButton label={t('bkOpenChat')} onPress={chat} />
      </View>
    </>
  ) : null;
  return (
    <>
      <ScrollView refreshControl={<RefreshControl refreshing={refreshing} onRefresh={onRefresh} />}>
        <View style={[s.sec, s.head]}>
          <Icon id={serviceIcon(sv ?? { code: b.service_code })} size={60} />
          <View style={s.headText}>
            <StageChip booking={b} />
            <Txt variant="title" color={cancelled ? light.inkMuted : light.ink}>
              {`${dateLabel(b.visit_date, lang)}\n${hourRange(b.start_hour, minutes, lang)}`}
            </Txt>
            <Txt variant="small" color={light.inkMuted}>
              {minutes
                ? `${service(b.service_code)} · ${t('bkAboutHours', { hours: Math.round(minutes / HOUR_MINUTES) || 1 })}`
                : service(b.service_code)}
            </Txt>
          </View>
        </View>
        {cancelled ? <CancelReason b={b} /> : <Steps b={b} />}
        {stage === 'done' && !b.reviewed ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${t('reviewTitle')} ${t('bkWriteReview')}`}
            onPress={review.open}
            style={s.review}
          >
            <Txt style={s.star} color={STAR} accessible={false}>
              ★
            </Txt>
            <Txt weight="700" style={s.grow}>
              {t('reviewTitle')}
            </Txt>
            <Txt variant="label" weight="700" color={light.brand}>
              {t('bkWriteReview')}
            </Txt>
            <MaterialIcons name="chevron-right" size={22} color={light.brand} style={s.chevron} />
          </Pressable>
        ) : null}
        {needsPrep && isActive(b) ? <Tools bookingId={b.id} /> : null}
        <View style={[s.sec, s.rows]}>
          {addressLine(b) ? (
            <Line icon="place">
              <Txt variant="small" color={light.inkMuted}>
                {t('bkVisitAddress')}
              </Txt>
              <Txt>{addressLine(b)}</Txt>
            </Line>
          ) : null}
          {paid != null && !cancelled ? (
            <Line icon="receipt-long" trailing={<Txt weight="700">{won(paid)}</Txt>}>
              <Txt>{t('dfSummaryPaid')}</Txt>
            </Line>
          ) : null}
          {isActive(b) ? <VisitNotes booking={b} /> : null}
        </View>
        <BookingTimeline bookingId={b.id} />
        <BookingIntake bookingId={b.id} />
        {stage === 'paid' || stage === 'done' ? (
          <View style={[s.sec, s.tight]}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('safetyEmergency')}
            </Txt>
            {stage === 'paid' ? (
              <>
                <Contact label={t('bkPolice')} number="112" />
                <Contact label={t('bkFire')} number="119" />
              </>
            ) : null}
            {phone ? <Contact label={t('bkSupport')} number={phone} /> : null}
          </View>
        ) : null}
      </ScrollView>
      {footer ? <View style={s.footer}>{footer}</View> : null}
      {cancel.ui}
      {review.ui}
    </>
  );
}

/** 예약 확정 → 서비스 완료, the step reached filled, the current one a ring (c20, c22). */
function Steps({ b }: { b: Booking }) {
  const { t, lang } = useT();
  const done = v1Stage(b) === 'done';
  const finished = typeof b.completed_at === 'string' ? b.completed_at : null;
  const steps: { label: string; on: boolean; current: boolean; note?: string }[] = [
    { label: t('bkStepConfirmedV1'), on: true, current: !done },
    {
      label: t('bkStepCompleted'),
      on: done,
      current: done,
      note: done && finished ? monthDay(seoulDate(new Date(finished)), lang) : undefined,
    },
  ];
  return (
    <View style={s.sec} accessibilityRole="progressbar" accessibilityValue={{ min: 1, max: 2, now: done ? 2 : 1 }}>
      {steps.map((st, i) => (
        <View key={st.label} style={[s.step, i < steps.length - 1 ? s.stepGap : null]}>
          {i < steps.length - 1 ? <View style={[s.rail, steps[i + 1]?.on ? s.railOn : null]} /> : null}
          <View style={[s.dot, st.on ? s.dotOn : null, st.current ? s.dotCurrent : null]} />
          <View style={s.grow}>
            <Txt
              weight={st.on || st.current ? '600' : undefined}
              color={st.on || st.current ? light.ink : light.inkMuted}
            >
              {st.label}
            </Txt>
            {st.note ? (
              <Txt variant="small" color={light.inkMuted}>
                {st.note}
              </Txt>
            ) : null}
          </View>
        </View>
      ))}
    </View>
  );
}

/** c24a: why it closed, in the same sentence as the chat line, and whether money was charged. */
function CancelReason({ b }: { b: Booking }) {
  const { t, system } = useT();
  const api = useApi();
  const threadId = b.thread_id;
  const lines = useQuery({
    queryKey: ['booking-closing-line', b.id],
    queryFn: () => listMessages(api, threadId ?? ''),
    enabled: !!threadId,
  });
  const last = [...(lines.data ?? [])].reverse().find((m) => {
    const body = (typeof m.body === 'object' && m.body !== null ? m.body : {}) as Record<string, unknown>;
    return m.kind === 'system' && CLOSING.has(String(body.code ?? ''));
  });
  const body = (last && typeof last.body === 'object' && last.body !== null ? last.body : {}) as Record<
    string,
    unknown
  >;
  const sentence = last
    ? system(String(body.code ?? ''), (body.params as Record<string, unknown> | undefined) ?? {})
    : t('cancelled');
  // The chat line goes on with "필요하시면 다시 신청해 주세요."; the reason is its first sentence.
  const reason = (sentence.split('. ')[0] ?? sentence).replace(/\.$/, '');
  const charged = (b.paid_amount ?? 0) > 0;
  return (
    <View style={[s.sec, s.tight]}>
      <Txt weight="700">{reason}</Txt>
      <Txt variant="small" color={light.inkSoft}>
        {charged ? t('cancelMethodLine') : t('bkCancelNoCharge')}
      </Txt>
    </View>
  );
}

/** 준비물 체크: the tools the customer readies, ticked on the phone (c20). */
function Tools({ bookingId }: { bookingId: string }) {
  const { t } = useT();
  const [on, setOn] = useState<Set<string>>(() => new Set(ticked.get(bookingId)));
  const toggle = (k: string) => {
    const next = new Set(on);
    if (!next.delete(k)) next.add(k);
    ticked.set(bookingId, next);
    setOn(next);
  };
  return (
    <View style={s.sec}>
      <View style={s.secHead}>
        <Txt variant="titleSmall" weight="700" accessibilityRole="header">
          {t('prepCheck')}
        </Txt>
        <Txt variant="small" color={light.inkMuted}>{`${on.size} / ${TOOLS.length}`}</Txt>
      </View>
      <View style={s.tools}>
        {TOOLS.map((k) => (
          <Pressable
            key={k}
            accessibilityRole="checkbox"
            accessibilityState={{ checked: on.has(k) }}
            onPress={() => toggle(k)}
            hitSlop={{ top: 4, bottom: 4 }}
            style={[s.tool, on.has(k) ? s.toolOn : null]}
          >
            <Txt variant="label" color={on.has(k) ? light.brand : light.ink}>
              {t(k)}
            </Txt>
          </Pressable>
        ))}
      </View>
    </View>
  );
}

function Line({
  icon,
  trailing,
  onPress,
  children,
}: {
  icon: ComponentProps<typeof MaterialIcons>['name'];
  trailing?: ReactNode;
  onPress?: () => void;
  children: ReactNode;
}) {
  return (
    <Pressable
      accessibilityRole={onPress ? 'button' : undefined}
      disabled={!onPress}
      onPress={onPress}
      style={[s.line, onPress ? s.touch : null]}
    >
      <MaterialIcons name={icon} size={22} color={light.inkMuted} />
      <View style={s.grow}>{children}</View>
      {trailing}
    </Pressable>
  );
}

function Contact({ label, number }: { label: string; number: string }) {
  return (
    <Pressable
      accessibilityRole="link"
      accessibilityLabel={`${label} ${number}`}
      onPress={() => void Linking.openURL(`tel:${number.replace(/[^0-9+]/g, '')}`)}
      hitSlop={{ top: (MIN_TOUCH - CONTACT) / 2, bottom: (MIN_TOUCH - CONTACT) / 2 }}
      style={s.contact}
    >
      <Txt variant="small" color={light.inkMuted}>
        {label}
      </Txt>
      <Txt weight="700">{number}</Txt>
    </Pressable>
  );
}

const noteText = (b: Booking, key: string) => {
  const v = (b.visit_notes as Record<string, unknown> | undefined)?.[key];
  return typeof v === 'string' ? v : '';
};

/** 방문 요청사항: a row with the first saved line; opens how to get in, parking, anything else, saved together. */
function VisitNotes({ booking }: { booking: Booking }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [open, setOpen] = useState(false);
  const [entry, setEntry] = useState(() => noteText(booking, 'entry'));
  const [parking, setParking] = useState(() => noteText(booking, 'parking'));
  const [other, setOther] = useState(() => noteText(booking, 'other'));
  const [busy, setBusy] = useState(false);
  const first = [entry, parking, other].map((v) => v.trim()).find((v) => v !== '');
  const save = async () => {
    setBusy(true);
    try {
      await saveNotes(api, booking.id, { entry: entry.trim(), parking: parking.trim(), other: other.trim() });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(booking.id) });
      toast(t('notesSaved'));
      setOpen(false);
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  const field = (label: string, value: string, set: (v: string) => void) => (
    <Field value={value} onChangeText={set} placeholder={label} accessibilityLabel={label} maxLength={NOTE_MAX} />
  );
  return (
    <>
      <Line
        icon="edit-note"
        onPress={() => setOpen(!open)}
        trailing={<MaterialIcons name={open ? 'expand-less' : 'chevron-right'} size={22} color={light.inkMuted} />}
      >
        <Txt>{t('visitNotes')}</Txt>
        {first && !open ? (
          <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
            {first}
          </Txt>
        ) : null}
      </Line>
      {open ? (
        <View style={s.notes}>
          {field(t('notesEntry'), entry, setEntry)}
          {field(t('notesParking'), parking, setParking)}
          {field(t('notesOther'), other, setOther)}
          <SecondaryButton label={t('save')} onPress={() => void save()} disabled={busy} />
        </View>
      ) : null}
    </>
  );
}

const DOT = 12;
const CONTACT = 26;

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  grow: { flex: 1 },
  sec: {
    paddingVertical: space.xl,
    paddingHorizontal: space.gutter,
    gap: space.sm,
    borderTopWidth: 1,
    borderTopColor: light.line,
  },
  head: { flexDirection: 'row', alignItems: 'flex-start', gap: 14, paddingTop: space.xs, borderTopWidth: 0 },
  headText: { flex: 1, gap: space.xs, alignItems: 'flex-start' },
  tight: { gap: space.xs },
  rows: { gap: space.md },
  secHead: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between' },
  step: { flexDirection: 'row', gap: space.md, alignItems: 'flex-start' },
  stepGap: { paddingBottom: space.lg },
  rail: { position: 'absolute', left: 5, top: 16, bottom: 0, width: 2, backgroundColor: light.line },
  railOn: { backgroundColor: light.brand },
  dot: {
    width: DOT,
    height: DOT,
    borderRadius: DOT / 2,
    marginTop: 5,
    borderWidth: 2,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  dotOn: { backgroundColor: light.brand, borderColor: light.brand },
  dotCurrent: { backgroundColor: light.surface, borderColor: light.brand },
  review: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    minHeight: 56,
    paddingHorizontal: space.gutter,
    // The line under it is the next section's top line.
    borderTopWidth: 1,
    borderColor: light.line,
  },
  star: { fontSize: 20, lineHeight: 24 },
  chevron: { marginLeft: -6 },
  tools: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  tool: {
    minHeight: 36,
    justifyContent: 'center',
    paddingHorizontal: 14,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
  },
  toolOn: { backgroundColor: light.primaryTint, borderColor: light.primaryTint },
  line: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  touch: { minHeight: MIN_TOUCH },
  notes: { gap: space.sm },
  contact: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: CONTACT },
  footer: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    padding: space.gutter,
    borderTopWidth: 1,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
});
