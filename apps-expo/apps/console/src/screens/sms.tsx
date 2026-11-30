// 문자 문안: the texts staff send to a booking's customer (M2.3). Admins edit the name and the text of each kind and see
// it filled with sample values as they type; the server checks it again on save (allowed values only, no account digits).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { isApiError, putSmsTemplate, smsTemplates, useApi, type SmsTemplates } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, useAdmin, useRun } from '../kit';

/** Save refusals with their own copy; the rest (literal_account) come from `err_<code>`. */
export const SMS_ERRORS: Record<string, MessageKey> = {
  unknown_variable: 'ntErrVar',
  unbalanced_braces: 'ntErrBraces',
  text_empty: 'ntErrEmpty',
  text_too_long: 'smsErrLong',
  invalid_text: 'smsErrChars',
};

export const SMS_LABELS: Record<string, MessageKey> = {
  deposit_guide: 'smsKindDepositGuide',
  intake_request: 'smsKindIntakeRequest',
  visit_guide: 'smsKindVisitGuide',
  clean_info: 'smsKindCleanInfo',
  inspection_request: 'smsKindInspectionRequest',
  balance_request: 'smsKindBalanceRequest',
  complete: 'smsKindComplete',
  addon_promo: 'smsKindAddonPromo',
};

/** The text with each known `{값}` replaced by its sample; unknown names stay as typed, so a typo shows. */
export function fillSample(body: string, samples: Record<string, string>): string {
  return body.replace(/\{([^{}]*)\}/g, (whole, name: string) => samples[name] ?? whole);
}

type Item = NonNullable<SmsTemplates['items']>[number];

export default function SmsScreen() {
  const { t } = useT();
  const q = useAdmin(['sms-templates'], smsTemplates);
  return (
    <Screen>
      <Muted>{t('smsIntro')}</Muted>
      <Loaded query={q}>
        {(d) => (
          <>
            {d.enabled ? null : <Muted>{t('smsOff')}</Muted>}
            <Muted>{t('smsThrottleNote', { minutes: d.throttle_minutes ?? 15 })}</Muted>
            {(d.items ?? []).map((item) => (
              <TemplateCard key={item.kind} item={item} samples={d.samples ?? {}} />
            ))}
          </>
        )}
      </Loaded>
    </Screen>
  );
}

function TemplateCard({ item, samples }: { item: Item; samples: Record<string, string> }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [title, setTitle] = useState(item.title ?? '');
  const [body, setBody] = useState(item.body ?? '');
  const label = SMS_LABELS[item.kind];
  const failure = (e: unknown) => {
    const key = isApiError(e) ? SMS_ERRORS[e.code] : undefined;
    return key ? t(key) : null;
  };
  return (
    <Card title={label ? t(label) : item.kind}>
      <Muted>{t('ntVars', { names: item.variables.map((v) => `{${v}}`).join(', ') })}</Muted>
      <LabeledField label={t('smsLabelField')} value={title} onChangeText={setTitle} />
      <LabeledField label={t('ntBodyField')} value={body} onChangeText={setBody} multiline />
      <View style={s.preview} accessibilityLiveRegion="polite">
        <Txt variant="label" color={light.inkSoft}>
          {t('ntPreviewResult')}
        </Txt>
        <Txt>{fillSample(body, samples)}</Txt>
      </View>
      <View style={s.buttons}>
        <PrimaryButton
          compact
          label={t('ntSave')}
          disabled={busy}
          onPress={() => void run(() => putSmsTemplate(api, item.kind, { title, body }), { done: 'cSaved', failure })}
        />
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  preview: { gap: space.xs, padding: space.md, backgroundColor: light.surfaceHigh, borderRadius: 10 },
});
