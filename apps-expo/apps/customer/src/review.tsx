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
  TextButton,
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
              <Txt variant="headline" color={n <= rating ? STAR : light.line}>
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
        <View style={s.photos}>
          {photos.map((url) => (
            <Image key={url} source={{ uri: url }} style={s.photo} contentFit="cover" />
          ))}
          {photos.length < MAX_REVIEW_PHOTOS ? (
            <TextButton label={`+ ${t('reviewPhotosAdd')}`} onPress={() => void addPhoto()} disabled={busy} />
          ) : null}
        </View>
        <Txt variant="small" color={light.inkMuted}>
          {t('reviewPhotosHint')}
        </Txt>
        <Txt variant="small" color={light.inkMuted}>
          {t('reviewRuleLine')}
        </Txt>
        <PrimaryButton label={t('reviewSubmit')} disabled={rating === 0} busy={busy} onPress={() => void send()} />
      </View>
    </BottomSheet>
  );
  return { open: () => setVisible(true), ui };
}

const PHOTO = 64;

const s = StyleSheet.create({
  body: { gap: space.md, paddingBottom: space.lg },
  stars: { flexDirection: 'row', justifyContent: 'center', gap: space.xs },
  star: { minWidth: MIN_TOUCH, minHeight: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  text: { minHeight: 96, textAlignVertical: 'top' },
  photos: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
  photo: { width: PHOTO, height: PHOTO, borderRadius: radii.chip },
});
