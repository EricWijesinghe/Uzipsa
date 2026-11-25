import { logout, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Hairline, ListRow } from '@uzipsa/ui';

import { SignInGate } from '../../src/gate';

export default function More() {
  const { t } = useT();
  const api = useApi();
  return (
    <SignInGate title={t('tabMore')} reason="account">
      <Hairline />
      <ListRow title={t('logout')} onPress={() => void logout(api)} />
    </SignInGate>
  );
}
