// 웹사이트 전후 사진 (M14.4), admin only, under the 배너 list: before/after photo pairs of DODA's own jobs for the
// website slider. Each row shows both photos, its switch decides whether the website shows it, the bin deletes it.

import { Image } from 'expo-image';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminShowcase,
  createShowcase,
  deleteShowcase,
  updateShowcase,
  upload,
  useApi,
  type ShowcasePair,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, PrimaryButton, SecondaryButton, TextButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { pickFile } from '../files';
import { Card, DialogScroll, LabeledField, Loaded, ToggleRow, useAdmin, useRun } from '../kit';

/** The server refuses larger photos; checked here first so a big file is not uploaded for nothing. */
export const MAX_PHOTO_BYTES = 3 * 1024 * 1024;
const ACCEPT = 'image/jpeg,image/png,image/webp';

export function ShowcaseSection() {
  const { t } = useT();
  const pairs = useAdmin(['showcase'], adminShowcase);
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<ShowcasePair | null>(null);
  const removingHeld = useHeld(removing);
  return (
    <Card title={t('scTitle')} right={<PrimaryButton compact label={t('scNew')} onPress={() => setAdding(true)} />}>
      <Txt variant="small" color={light.inkMuted}>
        {t('scNote')}
      </Txt>
      <Loaded query={pairs}>
        {(rows) =>
          rows.length === 0 ? (
            <EmptyState message={t('scEmpty')} />
          ) : (
            <View style={s.list}>
              {rows.map((p) => (
                <PairRow key={p.id} pair={p} onRemove={() => setRemoving(p)} />
              ))}
            </View>
          )
        }
      </Loaded>
      <Txt variant="small" color={light.inkMuted}>
        {t('scShownNote')}
      </Txt>
      {adding ? <PairForm onClose={() => setAdding(false)} /> : null}
      {removingHeld ? (
        <RemoveDialog visible={removing !== null} pair={removingHeld} onClose={() => setRemoving(null)} />
      ) : null}
    </Card>
  );
}

function PairRow({ pair, onRemove }: { pair: ShowcasePair; onRemove: () => void }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const caption = (lang === 'ko' ? pair.caption_ko : pair.caption_en) || pair.caption_ko;
  const setShown = (shown: boolean) =>
    void run(() => updateShowcase(api, pair.id, { caption_ko: pair.caption_ko, caption_en: pair.caption_en, shown }), {
      done: 'cSaved',
    });
  return (
    <View style={s.row}>
      <View style={s.photos}>
        <Image source={{ uri: pair.before }} style={s.photo} contentFit="cover" accessibilityLabel={t('scBefore')} />
        <Image source={{ uri: pair.after }} style={s.photo} contentFit="cover" accessibilityLabel={t('scAfter')} />
      </View>
      {caption ? <Txt>{caption}</Txt> : null}
      <ToggleRow label={t('scShown')} value={pair.shown} onChange={setShown} disabled={busy} />
      <View style={s.end}>
        <TextButton label={t('delete')} color={light.danger} onPress={onRemove} />
      </View>
    </View>
  );
}

function PhotoPick({ label, url, onPicked }: { label: string; url: string | null; onPicked: (url: string) => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run } = useRun();
  const [uploading, setUploading] = useState(false);
  const pick = async () => {
    const file = await pickFile(ACCEPT);
    if (file.size > MAX_PHOTO_BYTES) return toast(t('err_file_too_large'));
    setUploading(true);
    const out = await run(() => upload(api, file, file.name));
    setUploading(false);
    if (out) onPicked(out);
  };
  return (
    <View style={s.pick}>
      {url ? <Image source={{ uri: url }} style={s.photo} contentFit="cover" accessibilityLabel={label} /> : null}
      <SecondaryButton
        label={uploading ? t('cImageUploading') : label}
        onPress={() => void pick()}
        disabled={uploading}
      />
    </View>
  );
}

function PairForm({ onClose }: { onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [before, setBefore] = useState<string | null>(null);
  const [after, setAfter] = useState<string | null>(null);
  const [ko, setKo] = useState('');
  const [en, setEn] = useState('');
  const [shown, setShown] = useState(true);
  const save = async () => {
    if (!before || !after) return toast(t('scNeedBoth'));
    const ok = await run(
      () =>
        createShowcase(api, {
          before_url: before,
          after_url: after,
          caption_ko: ko.trim(),
          caption_en: en.trim(),
          shown,
        }),
      { done: 'cSaved' },
    );
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible
      title={t('scNew')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      busy={busy}
      onConfirm={() => void save()}
      onCancel={onClose}
    >
      <DialogScroll>
        <Txt variant="small" color={light.inkMuted}>
          {t('scNote')}
        </Txt>
        <PhotoPick label={t('scPickBefore')} url={before} onPicked={setBefore} />
        <PhotoPick label={t('scPickAfter')} url={after} onPicked={setAfter} />
        <LabeledField label={t('scCaptionKo')} value={ko} onChangeText={setKo} maxLength={120} />
        <LabeledField label={t('scCaptionEn')} value={en} onChangeText={setEn} maxLength={120} />
        <ToggleRow label={t('scShown')} value={shown} onChange={setShown} />
      </DialogScroll>
    </GlassDialog>
  );
}

function RemoveDialog({ visible, pair, onClose }: { visible: boolean; pair: ShowcasePair; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  return (
    <GlassDialog
      visible={visible}
      title={t('delete')}
      body={pair.caption_ko || t('scTitle')}
      confirmLabel={t('delete')}
      danger
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() =>
        void run(() => deleteShowcase(api, pair.id), { done: 'cDone' }).then((ok) => ok !== undefined && onClose())
      }
    />
  );
}

const s = StyleSheet.create({
  list: { gap: space.lg },
  row: { gap: space.sm, paddingVertical: space.sm, borderBottomWidth: 1, borderBottomColor: light.line },
  photos: { flexDirection: 'row', gap: space.sm },
  photo: { width: 160, height: 90, borderRadius: radii.chip, backgroundColor: light.surfaceHigh },
  pick: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  end: { alignSelf: 'flex-end' },
});
