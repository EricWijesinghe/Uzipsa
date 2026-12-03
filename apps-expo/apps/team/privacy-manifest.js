/**
 * PrivacyInfo.xcprivacy for the team and console (desk) apps. Collected types must match the App Store Connect answers
 * in docs/store/team-app.md and docs/store/console-desk-privacy.md: no tracking, no analytics, no advertising, every
 * purpose is the app's function. Required-reason APIs: the set React Native and Expo modules use, as the customer app
 * declares it (apps/customer/app.config.ts, left untouched while its build is in review).
 * CommonJS with a .d.ts beside it, as console/variants.js: Expo loads app.config.ts's imports with plain require.
 */
const TEAM_COLLECTED = [
  'Name',
  'PhoneNumber',
  'OtherFinancialInfo',
  'PhotosorVideos',
  'OtherUserContent',
  'CustomerSupport',
  'UserID',
  'DeviceID',
  'ProductInteraction',
  'CrashData',
];
const DESK_COLLECTED = ['Name', 'EmailAddress', 'UserID', 'CustomerSupport', 'OtherUserContent', 'ProductInteraction'];

/** Not linked to the person: crash reports are stripped of phone numbers and e-mails (client_errors, 14 days). */
const UNLINKED = new Set(['CrashData']);

function privacyManifest(types) {
  return {
    NSPrivacyTracking: false,
    NSPrivacyTrackingDomains: [],
    NSPrivacyCollectedDataTypes: types.map((type) => ({
      NSPrivacyCollectedDataType: `NSPrivacyCollectedDataType${type}`,
      NSPrivacyCollectedDataTypeLinked: !UNLINKED.has(type),
      NSPrivacyCollectedDataTypeTracking: false,
      NSPrivacyCollectedDataTypePurposes: ['NSPrivacyCollectedDataTypePurposeAppFunctionality'],
    })),
    NSPrivacyAccessedAPITypes: [
      {
        NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryUserDefaults',
        NSPrivacyAccessedAPITypeReasons: ['CA92.1'],
      },
      {
        NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryFileTimestamp',
        NSPrivacyAccessedAPITypeReasons: ['0A2A.1', '3B52.1', 'C617.1'],
      },
      {
        NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryDiskSpace',
        NSPrivacyAccessedAPITypeReasons: ['E174.1', '85F4.1'],
      },
      {
        NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategorySystemBootTime',
        NSPrivacyAccessedAPITypeReasons: ['35F9.1'],
      },
    ],
  };
}

module.exports = { TEAM_COLLECTED, DESK_COLLECTED, privacyManifest };
