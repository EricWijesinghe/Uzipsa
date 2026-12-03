import { describe, expect, it } from '@jest/globals';

import { allowsCleartext, appId, buildConfig, buildNumber, DEFAULT_APP_ID } from '../app.config';
import { apiBase } from '../src/api';
import { addressLine, dialUrl, kstDate, notesLines, spanRange, statusKey, statusTone } from '../src/jobs';
import { BIG_BUTTON, fieldMs, fieldType, MIN_TOUCH_FIELD } from '../src/kit';

// 2030-01-10 23:30 KST = 14:30 UTC.
const NOW = Date.UTC(2030, 0, 10, 14, 30);

describe('dates and spans', () => {
  it('counts days in Korean dates', () => {
    expect(kstDate(NOW)).toBe('2030-01-10');
    expect(kstDate(Date.UTC(2030, 0, 10, 15, 30))).toBe('2030-01-11'); // past midnight KST
    expect(spanRange('today', NOW)).toEqual(['2030-01-10', '2030-01-10']);
    expect(spanRange('tomorrow', NOW)).toEqual(['2030-01-11', '2030-01-11']);
    expect(spanRange('week', NOW)).toEqual(['2030-01-10', '2030-01-16']);
  });
});

describe('job labels', () => {
  it('maps every status', () => {
    expect([-1, 0, 1, 2, 3, 9].map(statusKey)).toEqual(['tmStCancelled', 'tmSt0', 'tmSt1', 'tmSt2', 'tmSt3', 'tmSt3']);
    expect([-1, 1, 2, 3].map(statusTone)).toEqual(['cancelled', 'requested', 'paid', 'done']);
  });

  it('builds dial links from digits only', () => {
    expect(dialUrl('tel', '010-1234-5678')).toBe('tel:01012345678');
    expect(dialUrl('sms', '+82 10 1234 5678')).toBe('sms:+821012345678');
  });

  it('joins the address and reads notes', () => {
    expect(addressLine({ address: null })).toBeNull();
    expect(addressLine({ address: { road_address: '서울 강남구 테헤란로 1', detail: ' ' } })).toBe(
      '서울 강남구 테헤란로 1',
    );
    expect(addressLine({ address: { road_address: '', detail: '' } })).toBeNull();
    expect(notesLines({ visit_notes: null })).toEqual([]);
    expect(notesLines({ visit_notes: { request: '현관 비번은 문자로', pets: 2, empty: ' ' } })).toEqual([
      '현관 비번은 문자로',
    ]);
  });
});

describe('field sizes and motion', () => {
  it('steps text up 2 pt and keeps primary buttons 72 px', () => {
    expect(fieldType('body')).toEqual({ fontSize: 17, lineHeight: 26 });
    expect(BIG_BUTTON).toBe(72);
    expect(MIN_TOUCH_FIELD).toBe(56);
    expect(fieldMs(280, false)).toBe(210);
    expect(fieldMs(280, true)).toBe(150);
  });
});

describe('app config', () => {
  it('defaults the store id and takes TEAM_APP_ID', () => {
    expect(appId({})).toBe(DEFAULT_APP_ID);
    expect(appId({ TEAM_APP_ID: 'kr.co.uzipsa.partner' })).toBe('kr.co.uzipsa.partner');
    expect(() => appId({ TEAM_APP_ID: 'Bad Id' })).toThrow('not a bundle id');
    const cfg = buildConfig({ TEAM_APP_ID: 'kr.co.uzipsa.partner' });
    expect(cfg.ios?.bundleIdentifier).toBe('kr.co.uzipsa.partner');
    expect(cfg.android?.package).toBe('kr.co.uzipsa.partner');
    expect(cfg.android?.allowBackup).toBe(false); // job photos and the store stay off cloud backups
    expect(cfg.userInterfaceStyle).toBe('light');
    expect(cfg.platforms).toEqual(['ios', 'android']);
  });

  it('declares the privacy manifest the store answers give (no tracking)', () => {
    const m = buildConfig({}).ios?.privacyManifests;
    expect(m?.NSPrivacyTracking).toBe(false);
    const types = m?.NSPrivacyCollectedDataTypes ?? [];
    expect(types.map((t) => t.NSPrivacyCollectedDataType)).toEqual(
      expect.arrayContaining([
        'NSPrivacyCollectedDataTypePhoneNumber',
        'NSPrivacyCollectedDataTypePhotosorVideos',
        'NSPrivacyCollectedDataTypeDeviceID',
      ]),
    );
    expect(types.every((t) => !t.NSPrivacyCollectedDataTypeTracking)).toBe(true);
    expect(
      types.find((t) => t.NSPrivacyCollectedDataType.endsWith('CrashData'))?.NSPrivacyCollectedDataTypeLinked,
    ).toBe(false);
    expect(m?.NSPrivacyAccessedAPITypes?.map((a) => a.NSPrivacyAccessedAPIType)).toContain(
      'NSPrivacyAccessedAPICategoryUserDefaults',
    );
  });

  it('ships its own icons and launch image, never the Expo default', () => {
    const cfg = buildConfig({});
    expect(cfg.ios?.icon).toBe('./assets/icon.png');
    expect(cfg.android?.icon).toBe('./assets/icon.png');
    expect(cfg.android?.adaptiveIcon?.foregroundImage).toBe('./assets/android-icon-foreground.png');
    expect(cfg.android?.adaptiveIcon?.backgroundColor).toBe('#3575E8'); // middle of the 2026-12-03 icon gradient
    expect(cfg.plugins).toContain('../customer/plugins/ios-splash');
  });

  it('checks build numbers', () => {
    expect(buildNumber({})).toBeUndefined();
    expect(buildNumber({ BUILD_NUMBER: '480000' })).toBe(480000);
    expect(() => buildNumber({ BUILD_NUMBER: '0' })).toThrow();
    expect(() => buildNumber({ BUILD_NUMBER: '1.5' })).toThrow();
  });

  it('allows plain http only off the store and needs https for a store build', () => {
    expect(allowsCleartext({ EXPO_PUBLIC_API_BASE: 'http://10.0.2.2:8080' })).toBe(true);
    expect(allowsCleartext({ EXPO_PUBLIC_API_BASE: 'https://work.example.kr' })).toBe(false);
    expect(allowsCleartext({ EAS_BUILD_PROFILE: 'production', EXPO_PUBLIC_API_BASE: 'http://x' })).toBe(false);
    expect(() => buildConfig({ EAS_BUILD_PROFILE: 'production', EXPO_PUBLIC_API_BASE: 'http://x' })).toThrow('https');
    expect(buildConfig({ EAS_BUILD_PROFILE: 'production', EXPO_PUBLIC_API_BASE: 'https://work.example.kr' }).name).toBe(
      'UzipsaTeam',
    );
  });

  it('reads the API base without a trailing slash', () => {
    expect(apiBase({ EXPO_PUBLIC_API_BASE: 'https://work.example.kr/' })).toBe('https://work.example.kr');
    expect(() => apiBase({})).toThrow('EXPO_PUBLIC_API_BASE');
  });
});
