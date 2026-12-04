// 콘텐츠 (design v1.9): the 배너 screen's banner rows (k09: "홈 배너 n / total", switched-off ones faded as 꺼 둠, the
// edit dialog k09a, the delete confirm k09b) and the 콘텐츠 tab of 쿠폰 · 콘텐츠 (x07b table, x07c post dialog).

import { Image } from 'expo-image';
import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import {
  adminContent,
  couponKinds,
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
  PrimaryButton,
  SecondaryButton,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { pickFile } from '../files';
import { DialogScroll, LabeledField, Loaded, localized, Muted, str, toInt, ToggleRow, useAdmin, useRun } from '../kit';
import { CellSwitch, Table, Td, Tr } from './table';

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

/** "12월 1일" / "Dec 1" in Seoul time; '' when there is no date. */
export function monthDay(iso: string | undefined, lang: string): string {
  if (!iso) return '';
  const at = new Date(iso);
  if (Number.isNaN(at.getTime())) return '';
  return new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    timeZone: 'Asia/Seoul',
  }).format(at);
}

/** Banner rows (k09): shown banners numbered "홈 배너 n / total" in their order, switched-off ones after. */
export function bannerRows(
  items: readonly ContentItem[],
): { item: ContentItem; place: number | null; total: number }[] {
  const banners = items.filter((i) => i.kind === 'banner');
  const on = banners.filter((i) => i.active !== false).sort((a, b) => (a.sort_order ?? 100) - (b.sort_order ?? 100));
  const off = banners.filter((i) => i.active === false);
  return [
    ...on.map((item, i) => ({ item, place: i + 1, total: on.length })),
    ...off.map((item) => ({ item, place: null, total: on.length })),
  ];
}

/** The console's names for the kinds 쿠폰 · 콘텐츠 shows (x07b): 공지 · 청소 팁 · 자주 묻는 질문. */
const SHOWN_KIND: Record<string, MessageKey> = { ...KIND_LABEL, tip: 'v9KindTip', faq: 'v9KindFaq' };
/** The kinds a new post can take (x07c). */
const POST_KINDS = ['notice', 'tip', 'faq'] as const;

/**
 * `only="banner"`: the 배너 screen (k09); otherwise the 콘텐츠 tab of 쿠폰 · 콘텐츠 (x07b), every kind but banners.
 * `children` follow the list (the 배너 screen's before/after photos).
 */
export function ContentList({ only, children }: { only?: string; children?: ReactNode }) {
  const { t } = useT();
  const items = useAdmin(['content'], adminContent);
  const [editing, setEditing] = useState<ContentItem | 'new' | null>(null);
  const [removing, setRemoving] = useState<ContentItem | null>(null);
  const editingHeld = useHeld(editing);
  const removingHeld = useHeld(removing);
  const banner = only === 'banner';
  return (
    <>
      <View style={s.end}>
        <PrimaryButton
          compact
          label={`+ ${t(banner ? 'cNewBanner' : 'v9NewPost')}`}
          onPress={() => setEditing('new')}
        />
      </View>
      <Loaded query={items}>
        {(rows) =>
          banner ? (
            <BannerTable rows={rows} onEdit={setEditing} onRemove={setRemoving} />
          ) : (
            <PostTable rows={rows.filter((i) => i.kind !== 'banner')} onEdit={setEditing} />
          )
        }
      </Loaded>
      {children}
      {editingHeld ? (
        <ContentForm
          key={editingHeld === 'new' ? 'new' : editingHeld.id}
          visible={editing !== null}
          item={editingHeld === 'new' ? null : editingHeld}
          kind={banner ? 'banner' : 'notice'}
          onClose={() => setEditing(null)}
        />
      ) : null}
      {removingHeld ? (
        <DeleteDialog visible={removing !== null} item={removingHeld} onClose={() => setRemoving(null)} />
      ) : null}
    </>
  );
}

function BannerTable({
  rows,
  onEdit,
  onRemove,
}: {
  rows: ContentItem[];
  onEdit: (i: ContentItem) => void;
  onRemove: (i: ContentItem) => void;
}) {
  const { t, lang } = useT();
  const shown = bannerRows(rows);
  if (shown.length === 0) return <EmptyState message={t('emptyList')} />;
  return (
    <Table>
      {shown.map(({ item, place, total }) => (
        <Tr key={item.id} faded={place === null} label={localized(item.title, lang)} onPress={() => onEdit(item)}>
          <Td flex={3}>
            <Txt style={s.cell}>{localized(item.title, lang)}</Txt>
            <Txt variant="small" color={light.inkMuted}>
              {place === null ? t('v9BannerOff') : t('v9BannerPlace', { n: place, total })}
            </Txt>
          </Td>
          <Td width={64} end>
            <TextButton label={t('delete')} color={light.inkMuted} onPress={() => onRemove(item)} />
          </Td>
        </Tr>
      ))}
    </Table>
  );
}

function PostTable({ rows, onEdit }: { rows: ContentItem[]; onEdit: (i: ContentItem) => void }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run } = useRun();
  if (rows.length === 0) return <EmptyState message={t('emptyList')} />;
  const setShown = (i: ContentItem, active: boolean) => {
    const body = contentBody({ ...contentDraft(i, i.kind, lang), active }, i, lang);
    if (body) void run(() => updateContent(api, i.id, body), { done: 'cSaved' });
  };
  return (
    <Table>
      <Tr head>
        <Td head>{t('v9ColKind')}</Td>
        <Td head flex={3}>
          {t('cTitleField')}
        </Td>
        <Td head>{t('v9ColPosted')}</Td>
        <Td head width={48} end>
          {t('v9ColShown')}
        </Td>
      </Tr>
      {rows.map((i) => (
        <Tr key={i.id} label={localized(i.title, lang)} onPress={() => onEdit(i)}>
          <Td muted>{t(SHOWN_KIND[i.kind] ?? 'cKind_notice')}</Td>
          <Td flex={3}>{localized(i.title, lang)}</Td>
          <Td muted>{monthDay(i.created_at, lang)}</Td>
          <Td width={48} end>
            <CellSwitch
              label={`${localized(i.title, lang)} ${t('v9ColShown')}`}
              value={i.active !== false}
              onChange={(on) => setShown(i, on)}
            />
          </Td>
        </Tr>
      ))}
    </Table>
  );
}

function DeleteDialog({ visible, item, onClose }: { visible: boolean; item: ContentItem; onClose: () => void }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const banner = item.kind === 'banner';
  return (
    <GlassDialog
      visible={visible}
      title={banner ? t('v9BannerDeleteTitle') : t('delete')}
      body={localized(item.title, lang)}
      confirmLabel={t('delete')}
      danger
      cancelLabel={t('close')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() =>
        void run(() => deleteContent(api, item.id), { done: 'cDone' }).then((ok) => ok !== undefined && onClose())
      }
    >
      {banner ? <Muted>{t('v9BannerDeleteBody')}</Muted> : null}
    </GlassDialog>
  );
}

function ContentForm({
  visible,
  item,
  kind,
  onClose,
}: {
  visible: boolean;
  item: ContentItem | null;
  kind: string;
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
  const banner = d.kind === 'banner';
  const kinds: string[] = POST_KINDS.includes(d.kind as (typeof POST_KINDS)[number])
    ? [...POST_KINDS]
    : [...POST_KINDS, d.kind];
  const title = banner ? t(item ? 'v9BannerEdit' : 'cNewBanner') : t(item ? 'v9PostEdit' : 'v9NewPost');
  return (
    <GlassDialog
      visible={visible}
      title={title}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      busy={busy || uploading}
      onConfirm={() => void save()}
      onCancel={onClose}
    >
      <DialogScroll>
        {banner ? null : (
          <>
            <Txt variant="label" color={light.inkSoft}>
              {t('v9ColKind')}
            </Txt>
            <FilterChips
              inset={0}
              wrap
              options={kinds.map((k) => ({ key: k, label: t(SHOWN_KIND[k] ?? 'cKind_notice') }))}
              value={d.kind}
              onChange={(k) => set({ kind: k })}
            />
          </>
        )}
        {d.kind === 'legal' ? (
          <LabeledField
            label={t('cSlug')}
            value={d.slug}
            onChangeText={(slug) => set({ slug })}
            autoCapitalize="none"
          />
        ) : null}
        <View style={s.split}>
          <View style={s.fields}>
            <LabeledField
              label={t(banner ? 'v9BannerTitle' : 'cTitleField')}
              value={d.title}
              onChangeText={(title) => set({ title })}
            />
            <LabeledField
              label={t(banner ? 'v9BannerDesc' : 'v9PostBody')}
              value={d.body}
              onChangeText={(body) => set({ body })}
              multiline={!banner}
            />
            {banner ? (
              <LabeledField
                label={t('v9BannerLink')}
                value={d.link}
                onChangeText={(link) => set({ link })}
                autoCapitalize="none"
              />
            ) : null}
            {banner ? <CouponLink link={d.link} onChange={(link) => set({ link })} /> : null}
            <ToggleRow
              label={t('v9ShowToCustomers')}
              hint={t(banner ? 'v9ShowHintBanner' : 'v9ShowHintPost')}
              value={d.active}
              onChange={(active) => set({ active })}
            />
          </View>
          {banner ? (
            <View style={s.picture}>
              <Txt variant="label" color={light.inkSoft}>
                {t('v9Image')}
              </Txt>
              <View style={s.preview}>
                {d.imageUrl ? (
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={t('cImageRemove')}
                    onPress={() => set({ imageUrl: null })}
                  >
                    <Image source={{ uri: d.imageUrl }} style={s.image} contentFit="contain" />
                  </Pressable>
                ) : null}
              </View>
              <SecondaryButton
                label={t(uploading ? 'cImageUploading' : 'v9ImageChange')}
                onPress={() => void pickImage()}
                disabled={uploading}
              />
              <Muted>{t('v9ImageRule')}</Muted>
            </View>
          ) : null}
        </View>
      </DialogScroll>
    </GlassDialog>
  );
}

const COUPON_LINK = 'coupon/';

/**
 * 배너에서 받기 (x07a): the switched-on banner coupon kinds as chips; one sets the link to `coupon/<id>`, so the
 * customer app shows 쿠폰 받기 on this banner. 없음 clears only a coupon link. Hidden while there are no such kinds.
 */
export function CouponLink({ link, onChange }: { link: string; onChange: (link: string) => void }) {
  const { t } = useT();
  const kinds = (useAdmin(['coupon-kinds'], couponKinds).data ?? []).filter((k) => k.moment === 'banner' && k.active);
  if (kinds.length === 0) return null;
  const isCoupon = link.startsWith(COUPON_LINK);
  return (
    <View style={s.couponLink}>
      <Txt variant="label" color={light.inkSoft}>
        {t('v9BannerCoupon')}
      </Txt>
      <FilterChips
        inset={0}
        wrap
        options={[
          { key: '', label: t('v9BannerNoCoupon') },
          ...kinds.map((k) => ({ key: `${COUPON_LINK}${k.id}`, label: k.name })),
        ]}
        value={isCoupon ? link : ''}
        onChange={(key) => onChange(key || (isCoupon ? '' : link))}
      />
    </View>
  );
}

const PREVIEW = 104;

const s = StyleSheet.create({
  end: { alignSelf: 'flex-end' },
  cell: { fontSize: 14, lineHeight: 20 },
  split: { flexDirection: 'row', flexWrap: 'wrap', gap: space.xl },
  fields: { flexGrow: 1, flexBasis: 240, gap: space.md },
  picture: { width: 220, gap: space.sm },
  preview: {
    height: PREVIEW,
    borderRadius: radii.tile,
    backgroundColor: light.surfaceHigh,
    alignItems: 'center',
    justifyContent: 'center',
  },
  image: { width: 72, height: 72 },
  couponLink: { gap: space.xs },
});
