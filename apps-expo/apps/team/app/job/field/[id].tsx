import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import * as ImagePicker from 'expo-image-picker';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../../src/router';
import { useState } from 'react';
import { Linking, Platform, Pressable, ScrollView, StyleSheet, View } from 'react-native';

import {
  addJobPhotos,
  balancePreview,
  jobField,
  removeJobPhoto,
  requestBalance,
  sendVisitGuide,
  setJobExtra,
  uploadPhoto,
  useApi,
  visitGuidePreview,
  type Collect,
  type FieldState,
  type PhotoSide,
  type TextPreview,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ErrorRetry, Field, light, radii, SecondaryButton, space } from '@uzipsa/ui';
import { GlassButton, GlassDialog } from '@uzipsa/ui/src/glass';

import { extraInput, fieldKey, fieldSteps, kstStamp, smsUrl } from '../../../src/field';
import { BigButton, Busy, Card, FadeIn, T, TeamScreen } from '../../../src/kit';

type Ask =
  | { kind: 'guide'; text: TextPreview }
  | { kind: 'balance'; text: TextPreview }
  | { kind: 'remove'; side: PhotoSide; url: string }
  | null;

/** `/v1/files/<name>?exp=…` (signed) → `<name>`. */
export const photoName = (url: string) => (url.split('?')[0] ?? '').split('/').pop() ?? '';

/**
 * Who collects the 잔금 the text asks for: the leader. The office option waits for an office account (M2.4); until then
 * its text could name no account.
 */
const BALANCE_COLLECT: Collect = 'leader';

/**
 * 현장: everything the leader does on site for one job, top to bottom in working order: 방문 안내, before photos,
 * 추가금, after photos, 검수 사인, 잔금 request. Each step saves at once; the office sees it live.
 */
export default function FieldScreen() {
  const api = useApi();
  const router = useRouter();
  const qc = useQueryClient();
  const { id = '' } = useLocalSearchParams<{ id: string }>();
  const { t, won, error } = useT();
  const q = useQuery({ queryKey: fieldKey(id), queryFn: () => jobField(api, id) });
  const [busy, setBusy] = useState<string | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [ask, setAsk] = useState<Ask>(null);
  const [extra, setExtra] = useState<{ amount: string; note: string } | null>(null);

  const act = async (name: string, run: () => Promise<FieldState | void>) => {
    setBusy(name);
    setProblem(null);
    try {
      const next = await run();
      if (next) qc.setQueryData(fieldKey(id), next);
      return true;
    } catch (e) {
      setProblem(error(e));
      return false;
    } finally {
      setBusy(null);
    }
  };

  const shoot = async (side: PhotoSide, camera: boolean) => {
    const allowed = camera
      ? await ImagePicker.requestCameraPermissionsAsync()
      : await ImagePicker.requestMediaLibraryPermissionsAsync();
    if (!allowed.granted) {
      setProblem(t('tmPhotoPermission'));
      return;
    }
    await act(`photo-${side}`, async () => {
      const options: ImagePicker.ImagePickerOptions = {
        mediaTypes: ['images'],
        quality: 0.7,
        allowsMultipleSelection: !camera,
        selectionLimit: 10,
      };
      const picked = camera
        ? await ImagePicker.launchCameraAsync(options)
        : await ImagePicker.launchImageLibraryAsync(options);
      if (picked.canceled || picked.assets.length === 0) return;
      const urls: string[] = [];
      for (const a of picked.assets) {
        urls.push(await uploadPhoto(api, { uri: a.uri, name: 'photo.jpg', type: a.mimeType ?? 'image/jpeg' }));
      }
      return addJobPhotos(api, id, side, urls);
    });
  };

  const preview = (kind: 'guide' | 'balance') =>
    act(kind, async () => {
      const text = kind === 'guide' ? await visitGuidePreview(api, id) : await balancePreview(api, id);
      setAsk({ kind, text });
    });

  const guideFromPhone = (text: TextPreview) =>
    act('guide', async () => {
      if (!text.phone) return;
      await Linking.openURL(smsUrl(text.phone, text.body, Platform.OS));
      return sendVisitGuide(api, id, 'device');
    });

  const back = (
    <GlassButton accessibilityLabel={t('back')} onPress={() => router.back()}>
      <MaterialIcons name="arrow-back" size={26} color={light.ink} />
    </GlassButton>
  );
  const f = q.data;
  const steps = f ? fieldSteps(f) : null;
  const extraForm = extra ?? { amount: f ? String(f.extra_amount) : '0', note: f?.extra_note ?? '' };
  const extraBody = extraInput(extraForm.amount, extraForm.note);
  const close = () => setAsk(null);

  const photos = (side: PhotoSide) =>
    f ? (
      <Card>
        <View style={s.row}>
          <T variant="titleSmall" weight="700">
            {side === 'before' ? t('fldBefore') : t('fldAfter')}
          </T>
          <T color={light.inkSoft}>{t('tmPhotoCount', { n: f.photo_counts[side] })}</T>
        </View>
        {f.photos[side].length > 0 ? (
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={s.thumbs}>
            {f.photos[side].map((url, i) => (
              <Pressable
                key={url}
                accessibilityRole="button"
                accessibilityLabel={`${side === 'before' ? t('fldBefore') : t('fldAfter')} ${i + 1}`}
                disabled={!!steps?.locked}
                onPress={() => setAsk({ kind: 'remove', side, url })}
              >
                <Image source={{ uri: url }} style={s.thumb} contentFit="cover" transition={240} />
              </Pressable>
            ))}
          </ScrollView>
        ) : null}
        {steps?.locked ? null : (
          <View style={s.row}>
            <View style={s.grow}>
              <SecondaryButton
                label={t('tmPhotoCamera')}
                onPress={() => void shoot(side, true)}
                disabled={busy !== null}
              />
            </View>
            <View style={s.grow}>
              <SecondaryButton
                label={t('tmPhotoAlbum')}
                onPress={() => void shoot(side, false)}
                disabled={busy !== null}
              />
            </View>
          </View>
        )}
      </Card>
    ) : null;

  return (
    <TeamScreen title={t('fldTitle')} left={back} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      {q.isPending ? (
        <Busy />
      ) : !f || !steps ? (
        <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
      ) : (
        <FadeIn style={s.stack}>
          {steps.locked ? (
            <Card>
              <T color={light.inkSoft}>{t('tmFieldLocked')}</T>
            </Card>
          ) : null}
          {problem ? <T color={light.danger}>{problem}</T> : null}
          <Card>
            <T variant="titleSmall" weight="700">
              {t('fldVisitGuide')}
            </T>
            <T color={light.inkSoft}>
              {f.visit_guide_sent_at ? t('tmSentAt', { at: kstStamp(f.visit_guide_sent_at) }) : t('fldNotSent')}
            </T>
            <SecondaryButton
              label={t('tmVisitGuideOpen')}
              onPress={() => void preview('guide')}
              disabled={busy !== null}
            />
          </Card>
          {photos('before')}
          <Card>
            <T variant="titleSmall" weight="700">
              {t('fldExtra')}
            </T>
            {steps.extra ? (
              <>
                <Field
                  value={extraForm.amount}
                  // Digits only (a pasted "abc" or "5,000원" keeps just its number).
                  onChangeText={(amount) => setExtra({ ...extraForm, amount: amount.replace(/\D/g, '') })}
                  keyboardType="number-pad"
                  accessibilityLabel={t('fldExtraAmount')}
                  placeholder={t('fldExtraAmount')}
                />
                <Field
                  value={extraForm.note}
                  onChangeText={(note) => setExtra({ ...extraForm, note })}
                  accessibilityLabel={t('fldExtraNote')}
                  placeholder={t('fldExtraNote')}
                  maxLength={200}
                />
                {/* Says why 저장 is off: an amount needs its reason. */}
                {!extraBody && extraForm.amount && !extraForm.note.trim() ? (
                  <T variant="small" color={light.inkSoft}>
                    {t('fldExtraNeedNote')}
                  </T>
                ) : null}
                <SecondaryButton
                  label={t('tmExtraSave')}
                  disabled={!extraBody || busy !== null}
                  onPress={() =>
                    void act('extra', async () => {
                      if (!extraBody) return;
                      const next = await setJobExtra(api, id, extraBody.amount, extraBody.note);
                      setExtra(null);
                      return next;
                    })
                  }
                />
              </>
            ) : (
              <T>{`${won(f.extra_amount)}${f.extra_note ? ` · ${f.extra_note}` : ''}`}</T>
            )}
          </Card>
          {photos('after')}
          <Card>
            <T variant="titleSmall" weight="700">
              {t('fldInspection')}
            </T>
            {f.inspection ? (
              <Image source={{ uri: f.inspection.photo }} style={s.sign} contentFit="contain" transition={240} />
            ) : (
              <T color={light.inkSoft}>{t('fldNoSign')}</T>
            )}
            {steps.locked ? null : (
              <SecondaryButton
                label={f.inspection ? t('tmSignAgain') : t('tmSignStart')}
                onPress={() => router.push({ pathname: '/job/sign/[id]', params: { id } })}
              />
            )}
          </Card>
          <Card>
            <T variant="titleSmall" weight="700">
              {t('fldBalance')}
            </T>
            <T color={light.inkSoft}>
              {f.balance_requested_at ? t('tmSentAt', { at: kstStamp(f.balance_requested_at) }) : t('fldNotSent')}
            </T>
          </Card>
          {steps.balance ? (
            <BigButton label={t('tmBalanceOpen')} onPress={() => void preview('balance')} busy={busy === 'balance'} />
          ) : null}
        </FadeIn>
      )}
      <GlassDialog
        visible={ask?.kind === 'guide'}
        title={t('fldVisitGuide')}
        confirmLabel={t('tmSendOffice')}
        cancelLabel={t('tmCancel')}
        busy={busy !== null}
        onCancel={close}
        onConfirm={() => void act('guide', () => sendVisitGuide(api, id, 'server')).then((ok) => ok && close())}
      >
        <T selectable>{ask?.kind === 'guide' ? ask.text.body : ''}</T>
        {ask?.kind === 'guide' && ask.text.phone ? (
          <SecondaryButton
            label={t('tmSendOwnPhone')}
            onPress={() => {
              const text = ask.text;
              close();
              void guideFromPhone(text);
            }}
          />
        ) : null}
      </GlassDialog>
      <GlassDialog
        visible={ask?.kind === 'balance'}
        title={t('fldBalance')}
        confirmLabel={t('tmSendOffice')}
        cancelLabel={t('tmCancel')}
        busy={busy !== null}
        onCancel={close}
        onConfirm={() =>
          void act('balance', () => requestBalance(api, id, BALANCE_COLLECT)).then((ok) => ok && close())
        }
      >
        <T selectable>{ask?.kind === 'balance' ? ask.text.body : ''}</T>
      </GlassDialog>
      <GlassDialog
        visible={ask?.kind === 'remove'}
        title={t('tmPhotoRemove')}
        confirmLabel={t('tmPhotoRemove')}
        cancelLabel={t('tmCancel')}
        danger
        busy={busy !== null}
        onCancel={close}
        onConfirm={() => {
          if (ask?.kind !== 'remove') return;
          const name = photoName(ask.url);
          void act('remove', () => removeJobPhoto(api, id, name)).then(() => close());
        }}
      >
        {ask?.kind === 'remove' ? <Image source={{ uri: ask.url }} style={s.sign} contentFit="contain" /> : null}
      </GlassDialog>
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.lg },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
  grow: { flex: 1 },
  thumbs: { gap: space.sm, paddingVertical: space.xs },
  thumb: { width: 88, height: 88, borderRadius: radii.tile, backgroundColor: light.surfaceHigh },
  sign: { width: '100%', height: 160, borderRadius: radii.tile, backgroundColor: light.surface },
});
