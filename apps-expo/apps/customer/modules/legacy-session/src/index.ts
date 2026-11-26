import { requireOptionalNativeModule } from 'expo';

/** The native reader of the 1.6.x app's secure storage. Null on the web and in tests (no native module). */
export interface LegacySessionNative {
  read(keys: string[]): Promise<Record<string, string>>;
  remove(keys: string[]): Promise<void>;
  /** Android: creates (or renames) the notification channel with this id; no-op on iOS. */
  ensureChannel(id: string, name: string): Promise<void>;
}

export const LegacySession = requireOptionalNativeModule<LegacySessionNative>('LegacySession');
