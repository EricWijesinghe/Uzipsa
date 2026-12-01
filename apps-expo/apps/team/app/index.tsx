import { useQuery } from '@tanstack/react-query';
import { Redirect } from 'expo-router';

import { myCapabilities, useApi, useSession } from '@uzipsa/api';

import { teamKeys } from '../src/api';
import { Busy } from '../src/kit';

/** Signed out: sign-in. Signed in: a leader's jobs, a worker's own page (tabs follow /v1/me/capabilities). */
export default function Index() {
  const api = useApi();
  const { signedIn } = useSession();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api), enabled: signedIn });
  if (!signedIn) return <Redirect href="/sign-in" />;
  if (me.isPending) return <Busy />;
  return <Redirect href={me.data?.actor === 'team_leader' ? '/jobs' : '/me'} />;
}
