import { ImageManipulator, SaveFormat } from 'expo-image-manipulator';
import * as ImagePicker from 'expo-image-picker';

import type { UploadFile } from '@uzipsa/api';

/** JPEG quality of an uploaded photo (the Flutter app used 85). */
const QUALITY = 0.85;
/** Longest side of an uploaded photo, as the Flutter app scaled them. */
export const MAX_SIDE = 2048;

/**
 * One photo from the library, ready for `uploadPhoto`; null when the customer closed the picker. The system picker
 * needs no library permission on current iOS and Android. Every photo is drawn again as a JPEG, at most 2048 px on its
 * longest side: that drops all metadata (EXIF, including the GPS position of the customer's home), turns HEIC into
 * JPEG, and keeps uploads small on mobile data.
 */
export async function pickPhoto(): Promise<UploadFile | null> {
  const r = await ImagePicker.launchImageLibraryAsync({ mediaTypes: ['images'], quality: 1, exif: false });
  const asset = r.canceled ? undefined : r.assets[0];
  if (!asset) return null;
  const context = ImageManipulator.manipulate(asset.uri);
  if (Math.max(asset.width, asset.height) > MAX_SIDE) {
    context.resize(asset.width >= asset.height ? { width: MAX_SIDE } : { height: MAX_SIDE });
  }
  const image = await context.renderAsync();
  const saved = await image.saveAsync({ format: SaveFormat.JPEG, compress: QUALITY });
  context.release();
  image.release();
  const base = (asset.fileName ?? 'photo').replace(/\.[^.]*$/, '');
  return { uri: saved.uri, name: `${base}.jpg`, type: 'image/jpeg' };
}
