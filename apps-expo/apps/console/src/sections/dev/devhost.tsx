// 개발자 주소 (developer, 설정 마법사, M5.3): the host that alone serves this developer console (/dev/), to the tailnet
// only (DEV_ALLOW; other address ranges only with the devhost command on the server). A server job, like the work host.
// The server keeps no copy of the value, so the card shows what was set here, not what is set.

import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { useApi } from '@uzipsa/api';
import { domains, waitHostJob } from '@uzipsa/api/src/dev';
import { useT } from '@uzipsa/i18n';
import { PrimaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Muted, Reveal, str, useAdmin } from '../../kit';
import { typedWorkHost } from './domains';
import { jobReason } from './jobs';
import { useAlive, useJob } from './server';

/** Caddy restarts with the new site; the agent allows it this long before the card leaves it to the update log. */
const SET_WAIT_MS = 10 * 60_000;

export function DevHostCard() {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const alive = useAlive();
  const { queue, busy } = useJob();
  const domain = str(useAdmin(['domains'], domains).data?.current);
  const [text, setText] = useState('');
  const [invalid, setInvalid] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [set, setSet] = useState<string | null>(null);
  const [status, setStatus] = useState<string | null>(null);

  const runJob = async (arg: string) => {
    setStatus(null);
    const job = await queue('devhost-set', arg, { done: 'cRbWorkRunning' });
    if (!job) return;
    setWaiting(true);
    try {
      const end = await waitHostJob(api, job.id, { limitMs: SET_WAIT_MS, alive });
      if (!alive()) return;
      if (end.state === 'ok') setSet(arg === 'off' ? null : arg);
      setStatus(
        end.state === 'ok'
          ? t(arg === 'off' ? 'dvhCleared' : 'dvhDone')
          : t('cRbDomainFailed', { reason: jobReason(t, end) ?? t('cRbDomainNoReason') }),
      );
    } catch (e) {
      if (alive()) toast(error(e));
    } finally {
      if (alive()) setWaiting(false);
    }
  };

  const save = () => {
    const h = typedWorkHost(text || `dev.${domain}`, domain);
    setInvalid(h === null);
    if (h) void runJob(h);
  };

  const off = busy || waiting;
  return (
    <Card title={t('dvhTitle')}>
      <Muted>{t('dvhHint')}</Muted>
      <LabeledField
        label={t('dvhTitle')}
        value={text}
        placeholder={`dev.${domain}`}
        onChangeText={setText}
        editable={!off}
        inputMode="url"
        autoCapitalize="none"
        autoCorrect={false}
        hint={invalid ? t('cRbWorkInvalid', { domain }) : undefined}
      />
      <View style={s.row}>
        <PrimaryButton compact label={t('save')} onPress={save} disabled={off} />
        <TextButton label={t('dvhClear')} onPress={() => void runJob('off')} disabled={off} />
        {set ? <TextButton label={t('dvhOpen')} onPress={() => void Linking.openURL(`https://${set}/dev/`)} /> : null}
      </View>
      <Reveal show={status !== null}>{status ? <Txt color={light.inkSoft}>{status}</Txt> : null}</Reveal>
    </Card>
  );
}

const s = StyleSheet.create({
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
});
