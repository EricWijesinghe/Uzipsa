import { useT } from '@uzipsa/i18n';

import { TeamScreen } from '../../src/kit';
import { TeamVaultCard } from '../../src/vault';

/** 공용 계정, opened from 더보기 (M10.4, feature.company_vault). */
export default function Vault() {
  const { t } = useT();
  return (
    <TeamScreen title={t('vltTeamTitle')}>
      <TeamVaultCard />
    </TeamScreen>
  );
}
