import { describe, expect, it } from '@jest/globals';

import { base64, crc32, encodePng, hasSignature, rasterize, signatureFile, SIGN_H, SIGN_W } from '../src/signature';

const u32 = (b: Uint8Array, at: number) => ((b[at]! << 24) | (b[at + 1]! << 16) | (b[at + 2]! << 8) | b[at + 3]!) >>> 0;

/** Test-side readers: the stored deflate blocks back to bytes, and base64 back to bytes (no Node APIs in app tests). */
function unstore(z: Uint8Array): Uint8Array {
  const out: number[] = [];
  let o = 2;
  for (;;) {
    const last = z[o]! & 1;
    const len = z[o + 1]! | (z[o + 2]! << 8);
    expect((z[o + 3]! | (z[o + 4]! << 8)) ^ len).toBe(0xffff);
    out.push(...z.subarray(o + 5, o + 5 + len));
    o += 5 + len;
    if (last) break;
  }
  expect(o + 4).toBe(z.length);
  return new Uint8Array(out);
}

const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
function unbase64(text: string): Uint8Array {
  const out: number[] = [];
  const clean = text.replace(/=+$/, '');
  for (let i = 0; i < clean.length; i += 4) {
    const n = [0, 1, 2, 3].reduce((acc, k) => (acc << 6) | Math.max(0, B64.indexOf(clean[i + k] ?? 'A')), 0);
    out.push((n >>> 16) & 255);
    if (i + 2 < clean.length) out.push((n >>> 8) & 255);
    if (i + 3 < clean.length) out.push(n & 255);
  }
  return new Uint8Array(out);
}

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
    const raw = unstore(png.subarray(41, 41 + idatLen));
    expect(raw.length).toBe((w + 1) * h);
    expect(raw[0]).toBe(0);
    expect([...raw.subarray(1, 6)]).toEqual([...px.subarray(0, 5)]);
    expect([...raw.subarray((w + 1) * 3 + 1, (w + 1) * 3 + 4)]).toEqual([...px.subarray(w * 3, w * 3 + 3)]);
    expect(u32(png, png.length - 4)).toBe(0xae426082); // the IEND chunk's well-known CRC
  });

  it('encodes base64 as RFC 4648 lists it', () => {
    const vectors: [string, string][] = [
      ['', ''],
      ['f', 'Zg=='],
      ['fo', 'Zm8='],
      ['foo', 'Zm9v'],
      ['foob', 'Zm9vYg=='],
      ['fooba', 'Zm9vYmE='],
      ['foobar', 'Zm9vYmFy'],
    ];
    for (const [plain, coded] of vectors) {
      expect(base64(new Uint8Array([...plain].map((c) => c.charCodeAt(0))))).toBe(coded);
    }
    const bytes = new Uint8Array(255).map((_, i) => (i * 37) % 256);
    expect([...unbase64(base64(bytes))]).toEqual([...bytes]);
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
    const png = unbase64(f.uri.split(',')[1]!);
    expect([u32(png, 16), u32(png, 20)]).toEqual([SIGN_W, SIGN_H]);
  });
});
