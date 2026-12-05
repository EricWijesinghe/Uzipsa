import { useQuery } from '@tanstack/react-query';
import { Redirect } from 'expo-router';

import { getSetupState, useApi, useSession } from '@uzipsa/api';

import { LANDING } from '../src/nav';

/**
 * Opening the site lands on 홈 when signed in (홈 goes on to 상담함 when 운영 규칙 says so). Signed out, a server with no owner yet opens the first-run
 * form; when the setup state cannot be read the login page is the safe default.
 */
export default function Index() {
  const api = useApi();
  const { signedIn } = useSession();
  const setup = useQuery({
    queryKey: ['setup-state'],
    queryFn: () => getSetupState(api),
    enabled: !signedIn,
    retry: false,
  });
  if (signedIn) return <Redirect href={`/${LANDING}`} />;
  if (setup.isPending) return null;
  return <Redirect href={setup.data?.needs_admin ? '/first-run' : '/login'} />;
}
