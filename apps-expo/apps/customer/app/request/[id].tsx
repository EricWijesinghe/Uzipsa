import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { cancelBooking, listMessages, queryKeys, useApi, type Booking } from '@uzipsa/api';
import { dateLabel, isActive, v1Stage } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import {
  ConfirmDialog,
  Icon,
  InfoRow,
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
import { useOpenChat } from '../../src/chat';
import { addressLine, hourRange, hourWindow, PREP_TOOLS } from '../../src/flow';
import { usePay } from '../../src/pay';
import { notesPreview } from '../../src/notes';
import { Loading, Screen, StageChip } from '../../src/screen';

const GLYPH = 22;

/**
 * 예약 상세 before payment (c13): the wished visit, what happens next, the tools to lay out, address and visit notes,
 * hairlines between the parts. 요청 취소 asks once (c13a) and cancels at once (nothing was paid); 상담 열기 opens the
 * chat where the payment request card is (the only place payment starts, c15). No reschedule in Version 1.
 */
export default function RequestStatus() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t } = useT();
  const router = useRouter();
  const booking = useBooking(id);
  const openChat = useOpenChat();
  const needsPrep = useServices().data?.find((x) => x.code === booking.data?.service_code)?.needs_preparation;
  const [asking, setAsking] = useState(false);
  const cancel = useCancelRequest(id, () => setAsking(false));
  const pay = usePay();
  const api = useApi();
  const b = booking.data;
  if (!b) {
    return (
      <Screen title={t('detailTitle')}>
        <Loading error={booking.error} onRetry={() => void booking.refetch()} />
      </Screen>
    );
  }
  const requested = v1Stage(b) === 'requested' && b.final_price != null;
  // 결제 요청: pay right here (the same flow as the chat card, against the latest price card in the chat).
  const payNow = async () => {
    const lines = b.thread_id ? await listMessages(api, b.thread_id).catch(() => []) : [];
    const card = [...lines].reverse().find((m) => m.kind === 'quote');
    if (card) await pay.start(b.id, card.id);
    else await openChat(b.service_code, b.id, b.thread_id);
  };
  return (
    <Screen
      title={t('detailTitle')}
      onRefresh={() => void booking.refetch()}
      refreshing={booking.isRefetching}
      footer={
        <View style={s.actions}>
          {isActive(b) ? (
            <TextButton label={t('reqCancel')} onPress={() => setAsking(true)} color={light.danger} />
          ) : null}
          <View style={s.grow}>
            <SecondaryButton
              tall
              label={t('reqOpenChat')}
              onPress={() => void openChat(b.service_code, b.id, b.thread_id)}
            />
          </View>
          {requested ? (
            <View style={s.grow}>
              <PrimaryButton label={t('quotePayFull')} onPress={() => void payNow()} busy={pay.busy} />
            </View>
          ) : null}
          {pay.ui}
          {/* In the footer so the dialog's buttons come after the page's own in reading order. */}
          <ConfirmDialog
            visible={asking}
            title={t('reqCancelTitle')}
            body={t('reqCancelBody')}
            confirmLabel={t('reqCancel')}
            cancelLabel={t('close')}
            onConfirm={() => void cancel.run()}
            onCancel={() => setAsking(false)}
            busy={cancel.busy}
            danger
          />
        </View>
      }
    >
      <Head booking={b} />
      <Part>
        <Next booking={b} />
      </Part>
      <Part>
        <VSteps />
      </Part>
      {needsPrep && isActive(b) ? (
        <Part>
          <PrepCheck />
        </Part>
      ) : null}
      <Part>
        <Place booking={b} />
        <Pressable accessibilityRole="button" onPress={() => router.push(`/visit-notes/${b.id}`)} style={s.line}>
          <MaterialIcons name="edit-note" size={GLYPH} color={light.inkMuted} />
          <View style={s.grow}>
            <Txt>{t('visitNotes')}</Txt>
            {notesPreview(b) ? (
              <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
                {notesPreview(b)}
              </Txt>
            ) : null}
          </View>
          <MaterialIcons name="chevron-right" size={GLYPH} color={light.inkMuted} />
        </Pressable>
      </Part>
    </Screen>
  );
}

/** Cancels a request before payment (명세 2-4: nothing to refund), then 내 예약 (c25). */
function useCancelRequest(bookingId: string, close: () => void) {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const run = async () => {
    setBusy(true);
    try {
      await cancelBooking(api, bookingId, 0);
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(bookingId) });
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      close();
      toast(t('reqCancelled'));
      router.replace('/bookings');
    } catch (e) {
      close();
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  return { run, busy };
}

/** The parts of the page sit on the background, a hairline between them (no cards). */
function Part({ children }: { children: ReactNode }) {
  return <View style={s.part}>{children}</View>;
}

function Head({ booking: b }: { booking: Booking }) {
  const { t, lang, service, duration } = useT();
  const consult = v1Stage(b) === 'consult';
  const day = dateLabel(b.visit_date, lang);
  const minutes = b.minutes ?? 0;
  return (
    <View style={s.head}>
      <Icon id={`svc_${b.service_code}`} size={60} />
      <View style={[s.grow, s.headText]}>
        <StageChip booking={b} />
        <Txt variant="title">
          {consult
            ? `${t('bkWished')} ${day}\n${hourWindow(b.start_hour, lang)}`
            : `${day}\n${hourRange(b.start_hour, b.minutes, lang)}`}
        </Txt>
        <Txt variant="small" color={light.inkMuted}>
          {minutes > 0
            ? `${service(b.service_code)} · ${t('about', { value: duration(minutes) })}`
            : service(b.service_code)}
        </Txt>
      </View>
    </View>
  );
}

/** While staff prepare the price: two lines, no box. After the payment request: the sent price. */
function Next({ booking: b }: { booking: Booking }) {
  const { t, won } = useT();
  if (v1Stage(b) === 'requested' && b.final_price != null) {
    return (
      <>
        <InfoRow label={t('payQuoteAmount')} value={won(b.final_price)} strong />
        <Txt variant="small" color={light.inkMuted}>
          {t('quotePayFullLine')}
        </Txt>
      </>
    );
  }
  return (
    <>
      <Txt weight="700">{t('waitingQuote')}</Txt>
      <Txt variant="small" color={light.inkSoft}>
        {b.estimate != null ? t('reqQuoteNote', { amount: won(b.estimate) }) : t('reqQuoteNoteBare')}
      </Txt>
    </>
  );
}

/** Two steps, the team step left out: 예약 확정 (ahead: payment confirms it), then 서비스 완료. */
function VSteps() {
  const { t } = useT();
  return (
    <View accessibilityRole="progressbar" accessibilityValue={{ min: 1, max: 2, now: 1 }}>
      <View style={s.step}>
        <View style={s.rail} />
        {/* Not reached yet (payment confirms it): an empty ring like the step after it, its hint says what comes. */}
        <View style={s.dot} />
        <View style={s.grow}>
          <Txt>{t('reqStepConfirmed')}</Txt>
          <Txt variant="small" color={light.inkMuted}>
            {t('reqStepConfirmedHint')}
          </Txt>
        </View>
      </View>
      <View style={[s.step, s.stepLast]}>
        <View style={s.dot} />
        <Txt color={light.inkMuted}>{t('bkStepCompleted')}</Txt>
      </View>
    </View>
  );
}

/** 준비물 체크: the tools as chips; tapping one ticks it off. */
function PrepCheck() {
  const { t } = useT();
  // shortcut: the ticks live on this screen only; store them per booking if customers ask to keep them.
  const [done, setDone] = useState<readonly string[]>([]);
  return (
    <>
      <View style={s.partHead}>
        <Txt variant="titleSmall" weight="700" accessibilityRole="header">
          {t('prepCheck')}
        </Txt>
        <Txt variant="small" color={light.inkMuted}>{`${done.length} / ${PREP_TOOLS.length}`}</Txt>
      </View>
      <View style={s.tools}>
        {PREP_TOOLS.map((k) => {
          const on = done.includes(k);
          return (
            <Pressable
              key={k}
              accessibilityRole="checkbox"
              accessibilityState={{ checked: on }}
              onPress={() => setDone((d) => (on ? d.filter((x) => x !== k) : [...d, k]))}
              style={[s.tool, on ? s.toolOn : null]}
            >
              <Txt variant="label" color={on ? light.brand : light.ink}>
                {t(k)}
              </Txt>
            </Pressable>
          );
        })}
      </View>
    </>
  );
}

function Place({ booking: b }: { booking: Booking }) {
  const { t } = useT();
  const a = (b.address ?? {}) as { size_pyeong?: unknown };
  // The address reads as on the booking screen ("월드컵북로 400 101호"); the size follows after a dot.
  const line = [addressLine(b), typeof a.size_pyeong === 'number' ? t('pyeong', { n: a.size_pyeong }) : ''].filter(
    (v) => v !== '',
  );
  if (line.length === 0) return null;
  return (
    <View style={s.line}>
      <MaterialIcons name="place" size={GLYPH} color={light.inkMuted} />
      <View style={s.grow}>
        <Txt variant="small" color={light.inkMuted}>
          {t('reqAddress')}
        </Txt>
        <Txt>{line.join(' · ')}</Txt>
      </View>
    </View>
  );
}

const DOT = 12;

const s = StyleSheet.create({
  grow: { flex: 1 },
  head: { flexDirection: 'row', alignItems: 'flex-start', gap: 14 },
  headText: { gap: space.xs, alignItems: 'flex-start' },
  part: {
    gap: space.sm,
    paddingTop: space.xl,
    borderTopWidth: 1,
    borderTopColor: light.line,
  },
  partHead: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between' },
  step: { flexDirection: 'row', gap: space.md, alignItems: 'flex-start', paddingBottom: space.lg },
  stepLast: { paddingBottom: 0 },
  rail: { position: 'absolute', left: DOT / 2 - 1, top: 16, bottom: 0, width: 2, backgroundColor: light.line },
  dot: {
    width: DOT,
    height: DOT,
    borderRadius: DOT / 2,
    borderWidth: 2,
    borderColor: light.line,
    backgroundColor: light.surface,
    marginTop: 5,
  },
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
  line: { flexDirection: 'row', alignItems: 'flex-start', gap: space.md, minHeight: 44 },
  actions: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
});
