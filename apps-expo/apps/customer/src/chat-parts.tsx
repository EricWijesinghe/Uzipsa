// Pieces of the chat room as drawn in DODA's design v1.9 (c14a-c24): header, day pill, team rows with the avatar,
// bubbles, the request card, the payment card in its three states, quick replies and the composer. Customer app only;
// the shared PayCard in @uzipsa/ui has no paid or closed look, so the chat draws its own.
import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from './router';
import type { ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { Field, Icon, MIN_TOUCH, PrimaryButton, Txt, light, radii, space, useFill } from '@uzipsa/ui';

const AVATAR = 28;
const SMALL_BUTTON = 36;
const SMALL_SLOP = (MIN_TOUCH - SMALL_BUTTON) / 2;
const BUBBLE_MAX = 250;
const TIME_TEXT = { fontSize: 11, lineHeight: 16 } as const;
const SYS_TEXT = { fontSize: 12, lineHeight: 17 } as const;

/** c15 머리: back arrow, the room name with the hours line under it, and an optional small button on the right. */
export function ChatHeader({ title, subtitle, right }: { title: string; subtitle?: string; right?: ReactNode }) {
  const router = useRouter();
  const { t } = useT();
  return (
    <View style={s.header}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t('back')}
        onPress={() => (router.canGoBack() ? router.back() : router.replace('/'))}
        style={s.back}
      >
        <MaterialIcons name="arrow-back" size={24} color={light.ink} />
      </Pressable>
      <View style={s.grow}>
        <Txt weight="700" numberOfLines={1} accessibilityRole="header">
          {title}
        </Txt>
        {subtitle ? (
          <Txt variant="small" color={light.inkMuted} numberOfLines={2}>
            {subtitle}
          </Txt>
        ) : null}
      </View>
      {right}
    </View>
  );
}

/** White pill button 36 tall (예약 보기, 오늘); reaches 44 pt through the slop. */
export function SmallButton({ label, onPress }: { label: string; onPress: () => void }) {
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress}
      hitSlop={{ top: SMALL_SLOP, bottom: SMALL_SLOP }}
      style={({ pressed }) => [s.small, pressed ? s.pressed : null]}
    >
      <Txt variant="label">{label}</Txt>
    </Pressable>
  );
}

/** Grey pill in the middle: the day, or the day with the 상담이 접수됐어요 line. */
export function DayPill({ text }: { text: string }) {
  return (
    <View style={s.pill}>
      <Txt color={light.inkMuted} style={[SYS_TEXT, s.center]}>
        {text}
      </Txt>
    </View>
  );
}

/** A team message: the 28 pt avatar, the content, the time at the bottom. */
export function TeamRow({ children, time }: { children: ReactNode; time?: string }) {
  const { t } = useT();
  return (
    <View style={s.row}>
      <Icon id="chat_team_avatar" size={AVATAR} label={t('chatTeam')} />
      <View style={s.shrink}>{children}</View>
      {time ? (
        <Txt color={light.inkMuted} style={TIME_TEXT}>
          {time}
        </Txt>
      ) : null}
    </View>
  );
}

export function Bubble({ mine = false, children }: { mine?: boolean; children: ReactNode }) {
  return <View style={[s.bubble, mine ? s.mine : null]}>{children}</View>;
}

/** 상담 요청 카드: the service name in the brand colour and label / value lines (희망 일정, 유형, 예상 금액). */
export function RequestCard({
  title,
  rows,
}: {
  title: string;
  rows: readonly (readonly [string, string, boolean?])[];
}) {
  return (
    <View style={s.request}>
      <Txt weight="700" color={light.brand}>
        {title}
      </Txt>
      {rows.map(([label, value, strong]) => (
        <View key={label} style={s.kv}>
          <Txt variant="small" color={light.inkMuted} style={s.kvLabel}>
            {label}
          </Txt>
          <Txt weight={strong ? '700' : undefined} style={s.grow}>
            {value}
          </Txt>
        </View>
      ))}
    </View>
  );
}

export type PayCardState =
  | { kind: 'open'; label: string; onPress: () => void; busy: boolean }
  | { kind: 'paid'; label: string }
  /** Waiting for the payment to settle (결제·입금 대기): grey, no check. */
  | { kind: 'off'; label: string }
  | { kind: 'closed'; label: string };

/**
 * 확정 견적 카드 (c15, c19, c24): 1.5 px brand border, the amount largest, the visit bold, the policy line, the staff
 * note, then 결제하기 (open), a grey ✓ 결제 완료 (paid) or a grey 취소된 요청이에요 with a line-colour border and a
 * faint amount (closed). The 잔금 card (deposit_mode percent) is the same card without a visit line.
 */
export function ChatPayCard({
  title,
  amount,
  visit,
  note,
  memo,
  state,
}: {
  title: string;
  amount: string;
  visit?: string;
  note: string;
  memo?: string;
  state: PayCardState;
}) {
  const closed = state.kind === 'closed';
  return (
    <View style={[s.pay, closed ? s.payClosed : null]}>
      <Txt variant="label" color={closed ? light.inkMuted : light.brand}>
        {title}
      </Txt>
      <Txt variant="amount" color={closed ? light.inkFaint : light.ink}>
        {amount}
      </Txt>
      {visit ? (
        <Txt weight="700" color={closed ? light.inkMuted : light.ink}>
          {visit}
        </Txt>
      ) : null}
      <Txt variant="small" color={closed ? light.inkMuted : light.inkSoft}>
        {note}
      </Txt>
      {memo ? (
        <Txt variant="small" color={light.inkMuted}>
          {memo}
        </Txt>
      ) : null}
      {state.kind === 'open' ? (
        <PrimaryButton label={state.label} onPress={state.onPress} busy={state.busy} />
      ) : (
        <View style={s.off} accessibilityRole="button" accessibilityState={{ disabled: true }}>
          {state.kind === 'paid' ? <MaterialIcons name="check" size={20} color={light.inkFaint} /> : null}
          <Txt variant="titleSmall" weight="700" color={light.inkFaint}>
            {state.label}
          </Txt>
        </View>
      )}
    </View>
  );
}

/** Ready answers above the composer; a tap sends one. */
export function QuickReplies({ options, onPick }: { options: readonly string[]; onPick: (text: string) => void }) {
  if (options.length === 0) return null;
  return (
    <ScrollView horizontal showsHorizontalScrollIndicator={false} style={s.quickRow} contentContainerStyle={s.quick}>
      {options.map((o) => (
        <Pressable
          key={o}
          accessibilityRole="button"
          onPress={() => onPick(o)}
          hitSlop={{ top: 4, bottom: 4 }}
          style={({ pressed }) => [s.chip, pressed ? s.pressed : null]}
        >
          <Txt variant="label" color={light.inkSoft}>
            {o}
          </Txt>
        </Pressable>
      ))}
    </ScrollView>
  );
}

/** Camera, a round field and the round send button (white arrow on the fill). */
export function Composer({
  value,
  onChange,
  onSend,
  onPhoto,
  busy,
  maxLength,
}: {
  value: string;
  onChange: (text: string) => void;
  onSend: () => void;
  onPhoto: () => void;
  busy: boolean;
  maxLength: number;
}) {
  const { t } = useT();
  const { fill, label } = useFill();
  const off = busy || value.trim() === '';
  return (
    <View style={s.composer}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t('chatPhoto')}
        disabled={busy}
        onPress={onPhoto}
        style={s.icon}
      >
        <MaterialIcons name="photo-camera" size={24} color={light.inkMuted} />
      </Pressable>
      <Field
        value={value}
        onChangeText={onChange}
        placeholder={t('chatHint')}
        accessibilityLabel={t('chatHint')}
        maxLength={maxLength}
        multiline
        // One line to start (the web drew two), so the hint sits level with the camera and send buttons.
        numberOfLines={1}
        style={s.input}
      />
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t('chatSend')}
        accessibilityState={{ disabled: off }}
        disabled={off}
        onPress={onSend}
        style={[s.send, { backgroundColor: off ? light.surfaceHigh : fill }]}
      >
        <MaterialIcons name="arrow-upward" size={22} color={off ? light.inkFaint : label} />
      </Pressable>
    </View>
  );
}

const s = StyleSheet.create({
  header: {
    minHeight: 60,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    paddingLeft: space.sm,
    paddingRight: space.md,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  back: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  grow: { flex: 1, minWidth: 0 },
  shrink: { flexShrink: 1 },
  small: {
    minHeight: SMALL_BUTTON,
    paddingHorizontal: 14,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
    alignItems: 'center',
    justifyContent: 'center',
  },
  pressed: { opacity: 0.85 },
  pill: {
    alignSelf: 'center',
    paddingHorizontal: 10,
    paddingVertical: 2,
    borderRadius: radii.pill,
    backgroundColor: light.surfaceHigh,
  },
  center: { textAlign: 'center' },
  row: { flexDirection: 'row', alignItems: 'flex-end', gap: space.sm },
  bubble: {
    maxWidth: BUBBLE_MAX,
    paddingVertical: 10,
    paddingHorizontal: 14,
    borderRadius: radii.tile,
    backgroundColor: light.surfaceHigh,
  },
  mine: { alignSelf: 'flex-end', backgroundColor: light.primaryTint },
  request: {
    width: BUBBLE_MAX,
    borderWidth: 1,
    borderColor: light.line,
    borderRadius: radii.tile,
    paddingVertical: 14,
    paddingHorizontal: space.lg,
    gap: space.sm,
    backgroundColor: light.surface,
  },
  kv: { flexDirection: 'row', gap: space.md, alignItems: 'baseline' },
  kvLabel: { width: 64 },
  pay: {
    borderWidth: 1.5,
    borderColor: light.brand,
    borderRadius: radii.tile,
    padding: space.lg,
    gap: space.sm,
    backgroundColor: light.surface,
  },
  payClosed: { borderColor: light.line },
  off: {
    minHeight: 56,
    marginTop: space.xs,
    borderRadius: radii.input,
    backgroundColor: light.surfaceHigh,
    flexDirection: 'row',
    gap: 6,
    alignItems: 'center',
    justifyContent: 'center',
  },
  quickRow: { flexGrow: 0 },
  quick: { gap: space.sm, paddingVertical: space.sm, paddingHorizontal: space.lg },
  chip: {
    minHeight: SMALL_BUTTON,
    justifyContent: 'center',
    paddingHorizontal: 14,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  composer: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    paddingVertical: space.sm,
    paddingHorizontal: space.md,
    borderTopWidth: 1,
    borderTopColor: light.line,
  },
  icon: { width: MIN_TOUCH - 8, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  input: {
    flex: 1,
    minHeight: MIN_TOUCH,
    maxHeight: 120,
    borderRadius: radii.pill,
    fontSize: 15,
    lineHeight: 20,
    paddingVertical: 12,
    textAlignVertical: 'center',
  },
  send: {
    width: MIN_TOUCH,
    height: MIN_TOUCH,
    borderRadius: MIN_TOUCH / 2,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
