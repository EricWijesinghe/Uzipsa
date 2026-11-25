import { useT } from '@uzipsa/i18n';

import { SignInGate } from '../../src/gate';

export default function Bookings() {
  const { t } = useT();
  return <SignInGate title={t('tabBookings')} reason="account" />;
}
