import { Redirect } from 'expo-router';

import { useSession } from '@uzipsa/api';

import { LANDING } from '../src/nav';

/** Opening the site lands on 상담함 when signed in. */
export default function Index() {
  const { signedIn } = useSession();
  return <Redirect href={signedIn ? `/${LANDING}` : '/login'} />;
}
