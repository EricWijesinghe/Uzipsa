// Icon of a service group or a service: one of the pictures the customer apps bundle, or the office's own upload.
// The preview copies the customer home tile (60 px plate, 40 px art, name under it) so the office sees the real look.

import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { upload, useApi } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Icon, SecondaryButton, Txt, isRemoteIcon, light, radii, space, useToast } from '@uzipsa/ui';
import { icons } from '@uzipsa/ui/src/icons';

import { pickFile } from './files';
import { Muted, useRun } from './kit';

/** Same limits as the server (ServiceIcons.java): it checks again after the upload. */
export const ICON_MAX_BYTES = 512 * 1024;
export const ICON_MIN_SIDE = 192;
const ICON_TYPES = ['image/png', 'image/webp'];

/** Every bundled picture a customer screen can show; console menu art and animation frames stay out. Services first. */
export const PICKER_ICONS: readonly string[] = Object.keys(icons)
  .filter((k) => !k.startsWith('c_') && !/_f\d\d$/.test(k))
  .sort((a, b) => Number(!/^(svc|group)_/.test(a)) - Number(!/^(svc|group)_/.test(b)) || a.localeCompare(b));

/** First reason a picked file cannot be an icon, or null. */
export function iconProblem(f: { type: string; size: number; width: number; height: number }): MessageKey | null {
  if (!ICON_TYPES.includes(f.type)) return 'err_icon_wrong_type';
  if (f.size > ICON_MAX_BYTES) return 'err_icon_too_big';
  if (f.width !== f.height) return 'err_icon_not_square';
  if (f.width < ICON_MIN_SIDE) return 'err_icon_too_small';
  return null;
}

/** Pixel size of a picked image; zero when the browser cannot decode it (then refused as the wrong type). */
async function sizeOf(file: Blob): Promise<{ width: number; height: number }> {
  try {
    const bitmap = await createImageBitmap(file);
    const size = { width: bitmap.width, height: bitmap.height };
    bitmap.close();
    return size;
  } catch {
    return { width: 0, height: 0 };
  }
}

export function IconPicker({
  value,
  fallback,
  name,
  onChange,
}: {
  /** A bundled key, an own picture's link, or '' for the service's default art. */
  value: string;
  /** What '' shows (services: their own `svc_<code>` art); without it there is no default choice. */
  fallback?: string;
  /** The title under the preview tile. */
  name: string;
  onChange: (icon: string) => void;
}) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [uploading, setUploading] = useState(false);
  const shown = value || fallback || '';
  const pickOwn = async () => {
    const file = await pickFile(ICON_TYPES.join(','));
    const problem = iconProblem({ type: file.type, size: file.size, ...(await sizeOf(file)) });
    if (problem) return toast(t(problem));
    setUploading(true);
    const url = await run(() => upload(api, file, file.name));
    setUploading(false);
    if (url) onChange(url);
  };
  const choice = (key: string, label: string, art: string) => (
    <Pressable
      key={key || 'default'}
      accessibilityRole="radio"
      accessibilityLabel={label}
      accessibilityState={{ selected: value === key }}
      onPress={() => onChange(key)}
      style={[s.choice, value === key ? s.chosen : null]}
    >
      <Icon id={art} size={40} />
    </Pressable>
  );
  return (
    <View style={s.box}>
      <Txt variant="label" color={light.inkSoft}>
        {t('cgIconLabel')}
      </Txt>
      <Muted>{t('cgIconHelp')}</Muted>
      <View style={s.previewRow}>
        <View style={s.preview} accessibilityLabel={t('cgIconPreview')}>
          <View style={s.tile}>
            <Icon id={shown} size={40} />
          </View>
          <Txt variant="small" style={s.center} numberOfLines={2}>
            {name}
          </Txt>
        </View>
        <View style={s.grow}>
          <Muted>{t('cgIconPreview')}</Muted>
          {isRemoteIcon(value) ? <Txt variant="small">{t('cgIconOwn')}</Txt> : null}
          <SecondaryButton label={t('cgIconUpload')} onPress={() => void pickOwn()} disabled={busy || uploading} />
          <Muted>{t('cgIconUploadHint')}</Muted>
        </View>
      </View>
      <Txt variant="label" color={light.inkSoft}>
        {t('cgIconBuiltIn')}
      </Txt>
      <View style={s.grid} accessibilityRole="radiogroup">
        {fallback ? choice('', t('cgIconDefault'), fallback) : null}
        {PICKER_ICONS.map((k) => choice(k, k, k))}
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  box: { gap: space.sm },
  previewRow: { flexDirection: 'row', gap: space.md, alignItems: 'flex-start' },
  preview: { width: 84, alignItems: 'center', gap: space.sm, paddingVertical: space.sm },
  tile: {
    width: 60,
    height: 60,
    borderRadius: radii.tile,
    backgroundColor: light.surfaceHigh,
    alignItems: 'center',
    justifyContent: 'center',
  },
  center: { textAlign: 'center' },
  grow: { flex: 1, gap: space.xs },
  grid: { flexDirection: 'row', flexWrap: 'wrap', gap: space.xs },
  choice: {
    width: 56,
    height: 56,
    borderRadius: radii.tile,
    backgroundColor: light.surfaceHigh,
    alignItems: 'center',
    justifyContent: 'center',
    borderWidth: 2,
    borderColor: 'transparent',
  },
  chosen: { borderColor: light.fill, backgroundColor: light.primaryTint },
});
