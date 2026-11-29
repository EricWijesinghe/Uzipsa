// 알림 문구: the push and inbox text of each event, per language. Save, preview with sample values, or go back to the
// built-in text. Only the variables listed for the event may appear in braces.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  isApiError,
  notifyTemplates,
  previewNotifyTemplate,
  putNotifyTemplate,
  resetNotifyTemplate,
  useApi,
  type Json,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, SecondaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, str, useAdmin, useRun } from '../kit';

export const NOTIFY_ERRORS: Record<string, MessageKey> = {
  unknown_variable: 'ntErrVar',
  unbalanced_braces: 'ntErrBraces',
  text_empty: 'ntErrEmpty',
  text_too_long: 'ntErrLong',
  invalid_text: 'ntErrChars',
};

type Lang = 'ko' | 'en';
interface Text {
  title: string;
  body: string;
}

/** The text shown in the form: the custom one when set, else the built-in one. */
export function shownText(item: Json, lang: Lang): Text & { custom: boolean } {
  const slot = (item[lang] ?? {}) as { default?: Text; custom?: Text | null };
  const text = slot.custom ?? slot.default ?? { title: '', body: '' };
  return { title: str(text.title), body: str(text.body), custom: !!slot.custom };
}

export default function NotifyScreen() {
  const { t } = useT();
  const templates = useAdmin(['notify-templates'], notifyTemplates);
  return (
    <Screen>
      <Muted>{t('ntIntro')}</Muted>
      <Loaded query={templates}>
        {(d) => (
          <>
            {(d.items ?? []).map((item) => (
              <EventCard key={str(item.kind)} item={item} />
            ))}
          </>
        )}
      </Loaded>
    </Screen>
  );
}

function EventCard({ item }: { item: Json }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [lang, setLang] = useState<Lang>('ko');
  const [texts, setTexts] = useState<Record<Lang, Text>>(() => ({
    ko: shownText(item, 'ko'),
    en: shownText(item, 'en'),
  }));
  const [preview, setPreview] = useState<string | null>(null);
  const kind = str(item.kind);
  const text = texts[lang];
  const failure = (e: unknown) => {
    const key = isApiError(e) ? NOTIFY_ERRORS[e.code] : undefined;
    return key ? t(key) : null;
  };
  const set = (patch: Partial<Text>) => setTexts({ ...texts, [lang]: { ...text, ...patch } });
  const restore = async () => {
    const ok = await run(() => resetNotifyTemplate(api, kind, lang), { done: 'ntRestored' });
    if (ok !== undefined) {
      const slot = (item[lang] ?? {}) as { default?: Text };
      set({ title: str(slot.default?.title), body: str(slot.default?.body) });
    }
  };
  const showPreview = async () => {
    const r = await run(() => previewNotifyTemplate(api, { kind, locale: lang, title: text.title, body: text.body }), {
      failure,
    });
    if (r) setPreview(`${str(r.title)}\n${str(r.body)}`);
  };
  const vars = ((item.variables ?? []) as string[]).map((v) => `{${v}}`).join(', ');
  return (
    <Card title={str(item.label) || kind}>
      <FilterChips
        inset={0}
        options={[
          { key: 'ko' as Lang, label: t('ntLangKo') },
          { key: 'en' as Lang, label: t('ntLangEn') },
        ]}
        value={lang}
        onChange={(l) => {
          setLang(l);
          setPreview(null);
        }}
      />
      {vars ? <Muted>{t('ntVars', { names: vars })}</Muted> : null}
      <LabeledField label={t('ntTitleField')} value={text.title} onChangeText={(title) => set({ title })} />
      <LabeledField label={t('ntBodyField')} value={text.body} onChangeText={(body) => set({ body })} multiline />
      {preview ? (
        <View style={s.preview}>
          <Txt variant="label" color={light.inkSoft}>
            {t('ntPreviewResult')}
          </Txt>
          <Txt>{preview}</Txt>
        </View>
      ) : null}
      <View style={s.buttons}>
        <SecondaryButton
          label={t('ntSave')}
          onPress={() =>
            void run(() => putNotifyTemplate(api, kind, lang, { title: text.title, body: text.body }), {
              done: 'cSaved',
              failure,
            })
          }
          disabled={busy}
        />
        <TextButton label={t('ntPreview')} onPress={() => void showPreview()} />
        <TextButton label={t('ntRestore')} color={light.inkSoft} onPress={() => void restore()} />
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  preview: { gap: space.xs, padding: space.md, backgroundColor: light.surfaceHigh, borderRadius: 10 },
});
