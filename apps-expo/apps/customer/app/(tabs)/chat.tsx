import { useT } from '@uzipsa/i18n';

import { SignInGate } from '../../src/gate';

export default function Chat() {
  const { t } = useT();
  return <SignInGate title={t('tabChat')} reason="chat" />;
}
