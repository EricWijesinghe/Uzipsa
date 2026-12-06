// The 3.1.0 store apps lack ExpoGlassEffect and ExpoBlur; a phone update loads each package only when its module is in.
/* eslint-disable @typescript-eslint/no-require-imports -- lazy on purpose */
import { requireOptionalNativeModule } from 'expo-modules-core';
import { Platform } from 'react-native';

const has = (name: string) => Platform.OS !== 'web' && requireOptionalNativeModule(name) !== null;

export const glassKit = (): typeof import('expo-glass-effect') | null =>
  has('ExpoGlassEffect') ? require('expo-glass-effect') : null;
export const blurKit = (): typeof import('expo-blur') | null => (has('ExpoBlur') ? require('expo-blur') : null);
