import { useQuery } from '@tanstack/react-query';
import { Share } from 'react-native';

import { exportMe, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { SecondaryButton, Txt, light } from '@uzipsa/ui';

import { Loading, Screen } from '../../src/screen';

/** 내 데이터 내려받기: everything the server holds about the customer, as JSON to read or share. */
export default function Export() {
  const { t } = useT();
  const api = useApi();
  const data = useQuery({ queryKey: ['export'], queryFn: () => exportMe(api), staleTime: 0, gcTime: 0 });
  const json = data.data ? JSON.stringify(data.data, null, 2) : '';
  return (
    <Screen
      title={t('pvExport')}
      footer={
        json ? (
          <SecondaryButton label={t('pvExportShare')} onPress={() => void Share.share({ message: json })} />
        ) : undefined
      }
    >
      <Txt variant="small" color={light.inkMuted}>
        {t('pvExportHint')}
      </Txt>
      {data.data === undefined ? <Loading error={data.error} onRetry={() => void data.refetch()} /> : null}
      {json ? (
        <Txt variant="small" selectable>
          {json}
        </Txt>
      ) : null}
    </Screen>
  );
}
