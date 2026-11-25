import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'expo-router';

import { logout, unwrap, useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Hairline, ListRow } from '@uzipsa/ui';

import { SignInGate } from '../../src/gate';

export default function More() {
  const { t } = useT();
  const api = useApi();
  const router = useRouter();
  const { signedIn } = useSession();
  // A new account that closed the name step is asked here.
  const me = useQuery({
    queryKey: ['me'],
    enabled: signedIn,
    queryFn: () => unwrap<{ name?: string | null }>(api.client.GET('/v1/me')),
  });
  const nameMissing = me.data !== undefined && !me.data.name?.trim();
  return (
    <SignInGate title={t('tabMore')} reason="account">
      {nameMissing ? (
        <ListRow
          title={t('profileLater')}
          onPress={() => router.push({ pathname: '/sign-in', params: { step: 'profile' } })}
        />
      ) : null}
      <Hairline />
      <ListRow title={t('logout')} onPress={() => void logout(api)} />
    </SignInGate>
  );
}
