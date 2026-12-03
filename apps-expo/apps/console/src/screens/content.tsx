// 콘텐츠: one list of content items, filtered to banners on the admin 배너 screen (banners.tsx) and to marketing items
// on 마케팅. "새 배너" adds one, a row opens the form, the bin deletes after a confirm. Switched-off items read 취소됨.
// Banners take an uploaded image.

import { Image } from 'expo-image';
import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import {
  adminContent,
  createContent,
  deleteContent,
  updateContent,
  upload,
  useApi,
  type ContentItem,
  type Json,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import {
  EmptyState,
  FilterChips,
  ListRow,
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { pickFile } from '../files';
import {
  Card,
  DialogScroll,
  LabeledField,
  Loaded,
  localized,
  Screen,
  str,
  toInt,
  ToggleRow,
  useAdmin,
  useRun,
  useWide,
} from '../kit';

export const CONTENT_KINDS = ['notice', 'news', 'tip', 'faq', 'banner', 'legal'] as const;
const KIND_LABEL: Record<string, MessageKey> = {
  notice: 'cKind_notice',
  news: 'cKind_news',
  tip: 'cKind_tip',
  faq: 'cKind_faq',
  banner: 'cKind_banner',
  legal: 'cKind_legal',
};

export interface ContentDraft {
  kind: string;
  slug: string;
  title: string;
  body: string;
  cardLabel: string;
  cardValue: string;
  imageUrl: string | null;
  link: string;
  order: string;
  active: boolean;
}

export function contentDraft(item: ContentItem | null, kind: string, lang = 'ko'): ContentDraft {
  const raw = (item ?? {}) as ContentItem & { slug?: string | null };
  return {
    kind: item?.kind ?? kind,
    slug: str(raw.slug),
    title: localized(item?.title, lang),
    body: localized(item?.body?.text, lang),
    cardLabel: localized(item?.body?.card?.label, lang),
    cardValue: localized(item?.body?.card?.value, lang),
    imageUrl: item?.image_url ?? null,
    link: str(item?.link),
    order: str(item?.sort_order ?? 100),
    active: item?.active ?? true,
  };
}

/** Sets this language's text and keeps the others the form does not show. */
const withLang = (old: unknown, lang: string, text: string): Record<string, string> => ({
  ...(old && typeof old === 'object' ? (old as Record<string, string>) : {}),
  [lang]: text,
});

/** Create/update body. Null when the title is empty. */
export function contentBody(d: ContentDraft, item: ContentItem | null, lang = 'ko'): Json | null {
  if (d.title.trim() === '') return null;
  const prev = (item ?? {}) as ContentItem & Json;
  return {
    kind: d.kind,
    slug: d.slug.trim() || null,
    title: withLang(prev.title, lang, d.title.trim()),
    body: {
      text: withLang(prev.body?.text, lang, d.body),
      card:
        d.kind === 'banner'
          ? {
              label: withLang(prev.body?.card?.label, lang, d.cardLabel),
              value: withLang(prev.body?.card?.value, lang, d.cardValue),
            }
          : null,
    },
    image_url: d.imageUrl,
    link: d.link.trim() || null,
    sort_order: toInt(d.order) ?? 100,
    starts_at: prev.starts_at ?? null,
    ends_at: prev.ends_at ?? null,
    active: d.active,
  };
}

/** `only` = one kind (the 배너 screen); otherwise every kind with a kind filter. `children` follow the list. */
export function ContentList({ only, children }: { only?: string; children?: ReactNode }) {
  const { t, lang } = useT();
  const wide = useWide();
  const items = useAdmin(['content'], adminContent);
  const [kind, setKind] = useState<string>(only ?? 'all');
  const [editing, setEditing] = useState<ContentItem | 'new' | null>(null);
  const [removing, setRemoving] = useState<ContentItem | null>(null);
  const editingHeld = useHeld(editing);
  const removingHeld = useHeld(removing);
  return (
    <Screen>
      {only ? null : (
        <FilterChips
          inset={0}
          wrap={wide}
          options={[
            { key: 'all', label: t('cContentKindAll') },
            ...CONTENT_KINDS.map((k) => ({ key: k, label: t(KIND_LABEL[k] as MessageKey) })),
          ]}
          value={kind}
          onChange={setKind}
        />
      )}
      <View style={s.start}>
        <PrimaryButton
          compact
          label={t(only === 'banner' ? 'cNewBanner' : 'cNewContent')}
          onPress={() => setEditing('new')}
        />
      </View>
      <Loaded query={items}>
        {(rows) => {
          const shown = rows.filter((i) => kind === 'all' || i.kind === kind);
          if (shown.length === 0) return <EmptyState message={t('emptyList')} />;
          return (
            <Card>
              {shown.map((i) => (
                <ListRow
                  inset={0}
                  key={i.id}
                  title={localized(i.title, lang)}
                  subtitle={t(KIND_LABEL[i.kind] ?? 'cKind_notice')}
                  onPress={() => setEditing(i)}
                  trailing={
                    <View style={s.trail}>
                      {/* A wrapper View: the row centres it (the pill itself keeps alignSelf flex-start). */}
                      {i.active === false ? (
                        <View>
                          <StatusPill tone="done" label={t('cgGroupHidden')} />
                        </View>
                      ) : null}
                      <TextButton label={t('delete')} color={light.danger} onPress={() => setRemoving(i)} />
                    </View>
                  }
                />
              ))}
            </Card>
          );
        }}
      </Loaded>
      {children}
      {editingHeld ? (
        <ContentForm
          key={editingHeld === 'new' ? 'new' : editingHeld.id}
          visible={editing !== null}
          item={editingHeld === 'new' ? null : editingHeld}
          kind={only ?? (kind === 'all' ? 'notice' : kind)}
          pickKind={!only}
          onClose={() => setEditing(null)}
        />
      ) : null}
      {removingHeld ? (
        <DeleteDialog visible={removing !== null} item={removingHeld} onClose={() => setRemoving(null)} />
      ) : null}
    </Screen>
  );
}

function DeleteDialog({ visible, item, onClose }: { visible: boolean; item: ContentItem; onClose: () => void }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  return (
    <GlassDialog
      visible={visible}
      title={t('delete')}
      body={localized(item.title, lang)}
      confirmLabel={t('delete')}
      danger
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() =>
        void run(() => deleteContent(api, item.id), { done: 'cDone' }).then((ok) => ok !== undefined && onClose())
      }
    />
  );
}

function ContentForm({
  visible,
  item,
  kind,
  pickKind,
  onClose,
}: {
  visible: boolean;
  item: ContentItem | null;
  kind: string;
  pickKind: boolean;
  onClose: () => void;
}) {
  const { t, lang } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [d, setD] = useState(() => contentDraft(item, kind, lang));
  const [uploading, setUploading] = useState(false);
  const set = (patch: Partial<ContentDraft>) => setD({ ...d, ...patch });
  const pickImage = async () => {
    const file = await pickFile('image/png,image/jpeg,image/webp');
    setUploading(true);
    const url = await run(() => upload(api, file, file.name));
    setUploading(false);
    if (url) set({ imageUrl: url });
  };
  const save = async () => {
    const body = contentBody(d, item, lang);
    if (!body) return toast(t('cInvalidValue'));
    const ok = await run(() => (item ? updateContent(api, item.id, body) : createContent(api, body)), {
      done: 'cSaved',
    });
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t(d.kind === 'banner' ? 'cNewBanner' : 'cNewContent')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      busy={busy || uploading}
      onConfirm={() => void save()}
      onCancel={onClose}
    >
      <DialogScroll>
        {pickKind ? (
          <FilterChips
            inset={0}
            options={CONTENT_KINDS.map((k) => ({ key: k, label: t(KIND_LABEL[k] as MessageKey) }))}
            value={d.kind}
            onChange={(k) => set({ kind: k })}
          />
        ) : null}
        {d.kind === 'legal' ? (
          <LabeledField
            label={t('cSlug')}
            value={d.slug}
            onChangeText={(slug) => set({ slug })}
            autoCapitalize="none"
          />
        ) : null}
        <LabeledField label={t('cTitleField')} value={d.title} onChangeText={(title) => set({ title })} />
        <LabeledField label={t('cBodyField')} value={d.body} onChangeText={(body) => set({ body })} multiline />
        {d.kind === 'banner' ? (
          <>
            <LabeledField
              label={t('cCardLabel')}
              value={d.cardLabel}
              onChangeText={(cardLabel) => set({ cardLabel })}
            />
            <LabeledField
              label={t('cCardValue')}
              value={d.cardValue}
              onChangeText={(cardValue) => set({ cardValue })}
            />
            <View style={s.imageRow}>
              {d.imageUrl ? (
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={t('cImageRemove')}
                  onPress={() => set({ imageUrl: null })}
                >
                  <Image source={{ uri: d.imageUrl }} style={s.image} contentFit="cover" />
                </Pressable>
              ) : null}
              <SecondaryButton
                label={t(uploading ? 'cImageUploading' : 'cImagePick')}
                onPress={() => void pickImage()}
                disabled={uploading}
              />
            </View>
          </>
        ) : null}
        <LabeledField label={t('cLink')} value={d.link} onChangeText={(link) => set({ link })} autoCapitalize="none" />
        <LabeledField
          label={t('cgGroupOrder')}
          value={d.order}
          onChangeText={(order) => set({ order })}
          keyboardType="number-pad"
        />
        <ToggleRow label={t('cActive')} value={d.active} onChange={(active) => set({ active })} />
        <Txt variant="small" color={light.inkMuted}>
          {t('cContentLangNote')}
        </Txt>
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  start: { alignSelf: 'flex-end' },
  trail: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  imageRow: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  image: { width: 120, height: 68, borderRadius: radii.chip, backgroundColor: light.surfaceHigh },
});
