import * as ImagePicker from 'expo-image-picker';

import type { UploadFile } from '@uzipsa/api';

/** JPEG quality of an uploaded photo (the Flutter app used 85). */
const QUALITY = 0.85;

/**
 * One photo from the library, ready for `uploadPhoto`; null when the customer closed the picker. The system picker
 * needs no library permission on current iOS and Android.
 * shortcut: photos are not scaled down to 2048 px as the Flutter app did; add expo-image-manipulator if uploads are
 * too large for the server's limit.
 */
export async function pickPhoto(): Promise<UploadFile | null> {
  const r = await ImagePicker.launchImageLibraryAsync({ mediaTypes: ['images'], quality: QUALITY });
  const asset = r.canceled ? undefined : r.assets[0];
  if (!asset) return null;
  return { uri: asset.uri, name: asset.fileName ?? 'photo.jpg', type: asset.mimeType ?? 'image/jpeg' };
}
