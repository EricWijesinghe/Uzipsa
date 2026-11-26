import * as Updates from 'expo-updates';

type UpdatesApi = Pick<typeof Updates, 'isEnabled' | 'checkForUpdateAsync' | 'fetchUpdateAsync'>;

/**
 * On return to the foreground: downloads a newer signed bundle from the install's server, used on the next launch
 * (the launch itself checks too, `checkAutomatically: ON_LOAD`). Any failure keeps the running bundle: offline, a bad
 * signature, or no route because the server was rolled back to a release without one. Returns whether one is waiting.
 */
export async function fetchUpdate(updates: UpdatesApi = Updates): Promise<boolean> {
  if (!updates.isEnabled) return false;
  try {
    const check = await updates.checkForUpdateAsync();
    if (!check.isAvailable) return false;
    return (await updates.fetchUpdateAsync()).isNew;
  } catch {
    return false;
  }
}
