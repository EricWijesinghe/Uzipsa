import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../src/router';
import { useState } from 'react';

import { useT } from '@uzipsa/i18n';
import { ListRow, Txt, light } from '@uzipsa/ui';

import { useServiceGroups } from '../src/api';
import { buildAgeService, homesFor, HOME_KEYS, HOMES } from '../src/quote';
import { Screen, Section } from '../src/screen';

/**
 * 이사·입주 chooser: from the home group it asks 신축 / 구축 (which service), then the home type; from a service
 * detail only the home type. Each home opens the estimate questions.
 */
export default function MoveChooser() {
  const { t } = useT();
  const router = useRouter();
  const params = useLocalSearchParams<{ service?: string; group?: string }>();
  const group = useServiceGroups().data?.find((g) => g.code === params.group);
  const [isNew, setIsNew] = useState<boolean | null>(null);
  const askBuild = !params.service;
  const service = params.service ?? (isNew === null ? null : buildAgeService(group?.config, isNew));
  const homes = askBuild ? homesFor(group?.config) : HOMES;

  return (
    <Screen title={askBuild ? t('hgMoveQuestion') : t('hgSizeQuestion')}>
      {askBuild ? (
        <Section>
          <ListRow
            inset={0}
            title={t('hgNewBuild')}
            subtitle={t('hgNewBuildBody')}
            selected={isNew === true}
            onPress={() => setIsNew(true)}
          />
          <ListRow
            inset={0}
            title={t('hgOldBuild')}
            subtitle={t('hgOldBuildBody')}
            selected={isNew === false}
            onPress={() => setIsNew(false)}
          />
        </Section>
      ) : null}
      {service ? (
        <Section title={askBuild ? t('hgSizeQuestion') : undefined}>
          {homes.map((h) => (
            <ListRow
              key={h}
              inset={0}
              title={t(HOME_KEYS[h])}
              subtitle={t('hgEstimateOnly')}
              onPress={() => router.push({ pathname: '/quote/[code]', params: { code: service, home: h } })}
            />
          ))}
          <Txt variant="small" color={light.inkMuted}>
            {t('hgEstimateNote')}
          </Txt>
        </Section>
      ) : null}
    </Screen>
  );
}
