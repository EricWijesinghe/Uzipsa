import { beforeEach, describe, expect, it, jest } from '@jest/globals';

import { MAX_SIDE, pickPhoto } from '../src/photo';

type Asset = { uri: string; fileName: string | null; mimeType: string | null; width: number; height: number };
const mockPicked: { result: { canceled: boolean; assets: Asset[] } } = { result: { canceled: true, assets: [] } };
const mockOps: { manipulated: string[]; resized: unknown[]; saved: unknown[] } = {
  manipulated: [],
  resized: [],
  saved: [],
};

jest.mock('expo-image-picker', () => ({ launchImageLibraryAsync: async () => mockPicked.result }));
jest.mock('expo-image-manipulator', () => {
  const image = {
    saveAsync: async (o: unknown) => (mockOps.saved.push(o), { uri: 'file:///cache/out.jpg', width: 1, height: 1 }),
    release: () => undefined,
  };
  const context = {
    resize: (size: unknown) => (mockOps.resized.push(size), context),
    renderAsync: async () => image,
    release: () => undefined,
  };
  return {
    SaveFormat: { JPEG: 'jpeg' },
    ImageManipulator: { manipulate: (uri: string) => (mockOps.manipulated.push(uri), context) },
  };
});

const pick = (asset: Partial<Asset>) => {
  mockPicked.result = {
    canceled: false,
    assets: [{ uri: 'file:///in', fileName: 'IMG_1.HEIC', mimeType: 'image/heic', width: 100, height: 100, ...asset }],
  };
};

beforeEach(() => {
  mockOps.manipulated = [];
  mockOps.resized = [];
  mockOps.saved = [];
});

describe('pickPhoto', () => {
  it('re-encodes every photo as JPEG, so HEIC and metadata never reach the server', async () => {
    pick({ width: 1200, height: 900 });
    expect(await pickPhoto()).toEqual({ uri: 'file:///cache/out.jpg', name: 'IMG_1.jpg', type: 'image/jpeg' });
    expect(mockOps.manipulated).toEqual(['file:///in']);
    expect(mockOps.resized).toEqual([]);
    expect(mockOps.saved).toEqual([{ format: 'jpeg', compress: 0.85 }]);
  });
  it('scales the longest side down to 2048 px', async () => {
    pick({ width: 4032, height: 3024 });
    await pickPhoto();
    pick({ width: 3024, height: 4032, fileName: null });
    expect(await pickPhoto()).toMatchObject({ name: 'photo.jpg' });
    expect(mockOps.resized).toEqual([{ width: MAX_SIDE }, { height: MAX_SIDE }]);
  });
  it('returns null when the picker is closed', async () => {
    mockPicked.result = { canceled: true, assets: [] };
    expect(await pickPhoto()).toBeNull();
    expect(mockOps.manipulated).toEqual([]);
  });
});
