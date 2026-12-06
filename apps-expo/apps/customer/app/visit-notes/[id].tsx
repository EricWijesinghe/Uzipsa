import { useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { queryKeys, saveNotes, useApi, type Booking } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Field, PrimaryButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { appendNote, NOTES_MAX, notesText } from '../../src/notes';
import { Loading, Screen } from '../../src/screen';

const CHIPS: readonly MessageKey[] = ['notesChipPet', 'notesChipCall', 'notesChipParking'];
const FIELD_HEIGHT = 140;

/**
 * 방문 요청사항 (c13b), from 예약 상세 (c13, c20): one text the team reads before the visit (also on the console's
 * booking, k07). A chip puts its sentence at the end. 저장 → back to the booking.
 */
export default function VisitNotes() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t } = useT();
  const booking = useBooking(id);
  if (!booking.data) {
    return (
      <Screen title={t('visitNotes')}>
        <Loading error={booking.error} onRetry={() => void booking.refetch()} />
      </Screen>
    );
  }
  return <NotesForm booking={booking.data} />;
}

function NotesForm({ booking }: { booking: Booking }) {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [text, setText] = useState(() => notesText(booking));
  const [used, setUsed] = useState<readonly MessageKey[]>([]);
  const [busy, setBusy] = useState(false);
  const entry = (booking.visit_notes as Record<string, unknown> | undefined)?.entry;

  const save = async () => {
    setBusy(true);
    try {
      // The old parking line now lives in the one text, so it is emptied here.
      await saveNotes(api, booking.id, {
        entry: typeof entry === 'string' ? entry : '',
        parking: '',
        other: text.trim(),
      });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(booking.id) });
      toast(t('notesSaved'));
      router.back();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t('visitNotes')}
      footer={<PrimaryButton label={t('save')} busy={busy} onPress={() => void save()} />}
    >
      <View style={s.body}>
        <Txt color={light.inkSoft}>{t('notesIntro')}</Txt>
        <Field
          value={text}
          onChangeText={setText}
          multiline
          maxLength={NOTES_MAX}
          accessibilityLabel={t('visitNotes')}
          style={s.field}
        />
        <Txt variant="small" color={light.inkMuted} style={s.count}>
          {`${text.length} / ${NOTES_MAX}`}
        </Txt>
        <View style={s.chips}>
          {CHIPS.map((k) => {
            const on = used.includes(k);
            return (
              <Pressable
                key={k}
                accessibilityRole="button"
                accessibilityState={{ selected: on }}
                onPress={() => {
                  setText((v) => appendNote(v, t(k)).slice(0, NOTES_MAX));
                  setUsed((u) => (on ? u : [...u, k]));
                }}
                style={[s.chip, on ? s.chipOn : null]}
              >
                <Txt variant="label" color={on ? light.brand : light.inkSoft}>
                  {t(k)}
                </Txt>
              </Pressable>
            );
          })}
        </View>
      </View>
    </Screen>
  );
}

const s = StyleSheet.create({
  body: { gap: space.md },
  field: { minHeight: FIELD_HEIGHT },
  count: { textAlign: 'right', marginTop: -space.xs },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  chip: {
    minHeight: 36,
    justifyContent: 'center',
    paddingHorizontal: 14,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  chipOn: { backgroundColor: light.primaryTint, borderColor: light.primaryTint },
});
