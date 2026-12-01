import { useQuery } from '@tanstack/react-query';
import { Redirect } from 'expo-router';
import { View } from 'react-native';

import { myCapabilities, useApi, useSession } from '@uzipsa/api';

import { light } from '@uzipsa/ui';

import { teamKeys } from '../src/api';

/** Signed out: sign-in. Signed in: a leader's jobs, a worker's own page (tabs follow /v1/me/capabilities). */
export default function Index() {
  const api = useApi();
  const { signedIn } = useSession();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api), enabled: signedIn });
  if (!signedIn) return <Redirect href="/sign-in" />;
  // Plain paper for the moment the role takes; the redirect target fades in over it.
  if (me.isPending) return <View style={{ flex: 1, backgroundColor: light.canvas }} />;
  return <Redirect href={me.data?.actor === 'team_leader' ? '/jobs' : '/me'} />;
}
