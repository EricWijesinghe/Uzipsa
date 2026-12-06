import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../../src/router';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { jobField, signInspection, uploadPhoto, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, light, SecondaryButton, space } from '@uzipsa/ui';
import { GlassButton } from '@uzipsa/ui/src/glass';

import { fieldKey } from '../../../src/field';
import { BigButton, Busy, Card, FadeIn, T, TeamScreen } from '../../../src/kit';
import { SignPad } from '../../../src/sign-pad';
import { hasSignature, signatureFile, type Stroke } from '../../../src/signature';

/**
 * 검수 사인: the customer reads the notice and signs on the leader's phone. The drawing is stored as an image with the
 * notice as shown; a new signature replaces the old until the office confirms the day.
 */
export default function SignScreen() {
  const api = useApi();
  const router = useRouter();
  const qc = useQueryClient();
  const { id = '' } = useLocalSearchParams<{ id: string }>();
  const { t, error } = useT();
  const field = useQuery({ queryKey: fieldKey(id), queryFn: () => jobField(api, id) });
  const [strokes, setStrokes] = useState<Stroke[]>([]);
  const [size, setSize] = useState({ w: 1, h: 1 });
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [drawing, setDrawing] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);

  const save = async () => {
    setBusy(true);
    setProblem(null);
    try {
      const url = await uploadPhoto(api, signatureFile(strokes, size.w, size.h), 'sign.png');
      const next = await signInspection(api, id, url, name.trim() || undefined);
      qc.setQueryData(fieldKey(id), next);
      router.back();
    } catch (e) {
      setProblem(error(e));
    } finally {
      setBusy(false);
    }
  };

  const back = (
    <GlassButton accessibilityLabel={t('back')} onPress={() => router.back()}>
      <MaterialIcons name="arrow-back" size={26} color={light.ink} />
    </GlassButton>
  );
  return (
    <TeamScreen title={t('fldInspection')} left={back} scrollEnabled={!drawing}>
      {field.isPending ? (
        <Busy />
      ) : (
        <FadeIn style={s.stack}>
          <Card>
            <T>{field.data?.inspection_notice ?? ''}</T>
          </Card>
          <SignPad
            strokes={strokes}
            onChange={setStrokes}
            onSize={(w, h) => setSize({ w, h })}
            onDrawing={setDrawing}
            label={t('tmSignHere')}
          />
          <View style={s.row}>
            <T color={light.inkSoft}>{t('tmSignHere')}</T>
            <SecondaryButton label={t('tmSignClear')} onPress={() => setStrokes([])} disabled={strokes.length === 0} />
          </View>
          <Field
            value={name}
            onChangeText={setName}
            placeholder={t('tmSignerName')}
            accessibilityLabel={t('tmSignerName')}
            maxLength={40}
          />
          {problem ? <T color={light.danger}>{problem}</T> : null}
          <BigButton
            label={t('tmSignSave')}
            onPress={() => void save()}
            disabled={!hasSignature(strokes)}
            busy={busy}
          />
        </FadeIn>
      )}
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.lg },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
});
