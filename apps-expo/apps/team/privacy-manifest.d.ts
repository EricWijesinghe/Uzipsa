import type { ExpoConfig } from 'expo/config';

export declare const TEAM_COLLECTED: readonly string[];
export declare const DESK_COLLECTED: readonly string[];
export declare function privacyManifest(
  types: readonly string[],
): NonNullable<NonNullable<ExpoConfig['ios']>['privacyManifests']>;
