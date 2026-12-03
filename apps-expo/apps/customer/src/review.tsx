import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { queryKeys, submitReview, uploadPhoto, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import {
  BottomSheet,
  Field,
  MIN_TOUCH,
  PrimaryButton,
  SecondaryButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';

import { pickPhoto } from './photo';
import { STAR } from './review-parts';

export const MAX_REVIEW_TEXT = 1000;
export const MAX_REVIEW_PHOTOS = 5;
const STARS = [1, 2, 3, 4, 5];

/** 후기 작성 (c23): five stars, up to 1000 characters, up to five photos. Sent once with an idempotency key. */
export function useReview(bookingId: string) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [visible, setVisible] = useState(false);
  const [rating, setRating] = useState(0);
  const [body, setBody] = useState('');
  const [photos, setPhotos] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);

  const addPhoto = async () => {
    setBusy(true);
    try {
      const file = await pickPhoto();
      if (file) {
        const url = await uploadPhoto(api, file);
        setPhotos((p) => [...p, url].slice(0, MAX_REVIEW_PHOTOS));
      }
    } catch {
      toast(t('reviewPhotoFailed'));
    } finally {
      setBusy(false);
    }
  };

  const send = async () => {
    setBusy(true);
    try {
      await submitReview(api, bookingId, { rating, body: body.trim(), photos });
      setVisible(false);
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(bookingId) });
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      toast(t('reviewSaved'));
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const ui = (
    <BottomSheet
      visible={visible}
      title={t('reviewSheetTitle')}
      onClose={() => setVisible(false)}
      closeLabel={t('close')}
    >
      <View style={s.body}>
        <Txt variant="small" color={light.inkMuted} style={s.centerText}>
          {t('reviewRuleLine')}
        </Txt>
        <View style={s.stars} accessibilityRole="radiogroup">
          {STARS.map((n) => (
            <Pressable
              key={n}
              accessibilityRole="radio"
              accessibilityLabel={t('reviewStarLabel', { n })}
              accessibilityState={{ checked: rating === n }}
              onPress={() => setRating(n)}
              style={s.star}
            >
              <Txt color={n <= rating ? STAR : light.line} style={s.starText}>
                ★
              </Txt>
            </Pressable>
          ))}
        </View>
        <Field
          value={body}
          onChangeText={setBody}
          placeholder={t('reviewHint')}
          accessibilityLabel={t('reviewHint')}
          maxLength={MAX_REVIEW_TEXT}
          multiline
          style={s.text}
        />
        <Txt variant="small" color={light.inkMuted} style={s.count}>
          {`${body.length} / ${MAX_REVIEW_TEXT}`}
        </Txt>
        <View style={s.photos}>
          {photos.map((url) => (
            <Image key={url} source={{ uri: url }} style={s.photo} contentFit="cover" />
          ))}
          {photos.length < MAX_REVIEW_PHOTOS ? (
            <SecondaryButton
              label={t('reviewPhotosAdd')}
              icon={<MaterialIcons name="add-photo-alternate" size={18} color={light.ink} />}
              onPress={() => void addPhoto()}
              disabled={busy}
            />
          ) : null}
          <Txt variant="small" color={light.inkMuted}>
            {t('reviewPhotosMax', { n: MAX_REVIEW_PHOTOS })}
          </Txt>
        </View>
        <PrimaryButton label={t('reviewSubmit')} disabled={rating === 0} busy={busy} onPress={() => void send()} />
      </View>
    </BottomSheet>
  );
  return { open: () => setVisible(true), ui };
}

const PHOTO = 64;
const STAR_SIZE = 34;

const s = StyleSheet.create({
  body: { gap: space.md, paddingBottom: space.lg },
  centerText: { textAlign: 'center', marginTop: -space.sm },
  // Design spec stars are 34 apart by 8; the 44 touch targets side by side give about that.
  stars: { flexDirection: 'row', justifyContent: 'center' },
  star: { minWidth: MIN_TOUCH, minHeight: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  starText: { fontSize: STAR_SIZE, lineHeight: MIN_TOUCH },
  text: { minHeight: 120, textAlignVertical: 'top' },
  count: { textAlign: 'right', marginTop: -space.sm },
  photos: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
  photo: { width: PHOTO, height: PHOTO, borderRadius: radii.chip },
});
