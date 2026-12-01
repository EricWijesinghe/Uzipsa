import { describe, expect, it } from '@jest/globals';
import { inflateSync } from 'node:zlib';

import { base64, crc32, encodePng, hasSignature, rasterize, signatureFile, SIGN_H, SIGN_W } from '../src/signature';

const u32 = (b: Uint8Array, at: number) => ((b[at]! << 24) | (b[at + 1]! << 16) | (b[at + 2]! << 8) | b[at + 3]!) >>> 0;

describe('signature image', () => {
  it('needs more than a tap to count as signed', () => {
    expect(hasSignature([[{ x: 1, y: 1 }]])).toBe(false);
    expect(hasSignature([Array.from({ length: 12 }, (_, i) => ({ x: i, y: i }))])).toBe(true);
  });

  it('draws the strokes scaled from the pad, ink on white', () => {
    const px = rasterize(
      [
        [
          { x: 0, y: 50 },
          { x: 100, y: 50 },
        ],
      ],
      100,
      100,
      200,
      100,
    );
    expect(px[50 * 200 + 100]).toBe(0);
    expect(px[50 * 200 + 199]).toBe(0);
    expect(px[5 * 200 + 100]).toBe(255);
  });

  it('writes a PNG any decoder reads back pixel for pixel', () => {
    const w = 300;
    const h = 250; // more than one stored deflate block
    const px = new Uint8Array(w * h).map((_, i) => i % 251);
    const png = encodePng(px, w, h);
    expect([...png.subarray(0, 8)]).toEqual([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    expect(String.fromCharCode(...png.subarray(12, 16))).toBe('IHDR');
    expect([u32(png, 16), u32(png, 20)]).toEqual([w, h]);
    expect(u32(png, 29)).toBe(crc32(png.subarray(12, 29)));
    const idatLen = u32(png, 33);
    expect(String.fromCharCode(...png.subarray(37, 41))).toBe('IDAT');
    const raw = inflateSync(Buffer.from(png.subarray(41, 41 + idatLen)));
    expect(raw.length).toBe((w + 1) * h);
    expect(raw[0]).toBe(0);
    expect([...raw.subarray(1, 6)]).toEqual([...px.subarray(0, 5)]);
    expect([...raw.subarray((w + 1) * 3 + 1, (w + 1) * 3 + 4)]).toEqual([...px.subarray(w * 3, w * 3 + 3)]);
    expect(u32(png, png.length - 4)).toBe(0xae426082); // the IEND chunk's well-known CRC
  });

  it('encodes base64 as the platform does', () => {
    for (const n of [0, 1, 2, 3, 4, 5, 255]) {
      const bytes = new Uint8Array(n).map((_, i) => (i * 37) % 256);
      expect(base64(bytes)).toBe(Buffer.from(bytes).toString('base64'));
    }
  });

  it('hands the upload a PNG data URI', () => {
    const f = signatureFile(
      [
        [
          { x: 10, y: 10 },
          { x: 90, y: 40 },
        ],
      ],
      100,
      50,
    );
    expect(f.type).toBe('image/png');
    expect(f.uri.startsWith('data:image/png;base64,iVBORw0KGgo')).toBe(true);
    const png = Buffer.from(f.uri.split(',')[1]!, 'base64');
    expect([u32(png, 16), u32(png, 20)]).toEqual([SIGN_W, SIGN_H]);
  });
});
