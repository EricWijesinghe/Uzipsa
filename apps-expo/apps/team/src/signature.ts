// 검수 사인 as an image without a native module: the pad keeps the strokes as points, and this file draws them into a
// grayscale bitmap and writes it as a PNG (stored deflate blocks, no compression library), base64 for a data: upload.

export type Point = { x: number; y: number };
export type Stroke = Point[];

/** The stored signature: wide enough to read, small enough (~145 KB) for a slow field connection. */
export const SIGN_W = 600;
export const SIGN_H = 240;
/** Pen radius in bitmap pixels. */
const PEN = 3;
const INK = 0;
const PAPER = 255;
/** A stored deflate block holds at most this many bytes. */
const BLOCK = 65_535;

/** Whether there is enough ink to count as a signature (a tap or a stray dot does not). */
export function hasSignature(strokes: readonly Stroke[], min = 12): boolean {
  return strokes.reduce((n, s) => n + s.length, 0) >= min;
}

/** The strokes drawn black on white, scaled from a pad of `padW` x `padH` points. One byte per pixel, row by row. */
export function rasterize(strokes: readonly Stroke[], padW: number, padH: number, w = SIGN_W, h = SIGN_H): Uint8Array {
  const px = new Uint8Array(w * h).fill(PAPER);
  const sx = w / Math.max(1, padW);
  const sy = h / Math.max(1, padH);
  const dot = (cx: number, cy: number) => {
    for (let y = Math.max(0, Math.floor(cy - PEN)); y <= Math.min(h - 1, Math.ceil(cy + PEN)); y++) {
      for (let x = Math.max(0, Math.floor(cx - PEN)); x <= Math.min(w - 1, Math.ceil(cx + PEN)); x++) {
        if ((x - cx) ** 2 + (y - cy) ** 2 <= PEN * PEN) px[y * w + x] = INK;
      }
    }
  };
  for (const stroke of strokes) {
    stroke.forEach((p, i) => {
      const a = stroke[i - 1] ?? p;
      const [x0, y0, x1, y1] = [a.x * sx, a.y * sy, p.x * sx, p.y * sy];
      const steps = Math.max(1, Math.ceil(Math.hypot(x1 - x0, y1 - y0)));
      for (let k = 0; k <= steps; k++) dot(x0 + ((x1 - x0) * k) / steps, y0 + ((y1 - y0) * k) / steps);
    });
  }
  return px;
}

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

export function crc32(bytes: Uint8Array): number {
  let c = 0xffffffff;
  for (const b of bytes) c = CRC_TABLE[(c ^ b) & 0xff]! ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function adler32(bytes: Uint8Array): number {
  let a = 1;
  let b = 0;
  for (const v of bytes) {
    a = (a + v) % 65_521;
    b = (b + a) % 65_521;
  }
  return ((b << 16) | a) >>> 0;
}

const u32 = (n: number) => [(n >>> 24) & 0xff, (n >>> 16) & 0xff, (n >>> 8) & 0xff, n & 0xff];

function chunk(kind: string, data: Uint8Array): number[] {
  const body = new Uint8Array(4 + data.length);
  for (let i = 0; i < 4; i++) body[i] = kind.charCodeAt(i);
  body.set(data, 4);
  return [...u32(data.length), ...body, ...u32(crc32(body))];
}

/** zlib stream of stored (uncompressed) deflate blocks. */
function zlibStored(raw: Uint8Array): Uint8Array {
  const blocks = Math.max(1, Math.ceil(raw.length / BLOCK));
  const out = new Uint8Array(2 + raw.length + blocks * 5 + 4);
  out[0] = 0x78;
  out[1] = 0x01;
  let o = 2;
  for (let i = 0; i < blocks; i++) {
    const part = raw.subarray(i * BLOCK, Math.min(raw.length, (i + 1) * BLOCK));
    out[o++] = i === blocks - 1 ? 1 : 0;
    out[o++] = part.length & 0xff;
    out[o++] = part.length >>> 8;
    out[o++] = ~part.length & 0xff;
    out[o++] = (~part.length >>> 8) & 0xff;
    out.set(part, o);
    o += part.length;
  }
  out.set(u32(adler32(raw)), o);
  return out;
}

/** An 8-bit grayscale PNG of `px` (w x h, one byte per pixel). */
export function encodePng(px: Uint8Array, w: number, h: number): Uint8Array {
  const raw = new Uint8Array((w + 1) * h);
  for (let y = 0; y < h; y++) raw.set(px.subarray(y * w, (y + 1) * w), y * (w + 1) + 1); // filter byte 0 per row
  const header = new Uint8Array([...u32(w), ...u32(h), 8, 0, 0, 0, 0]);
  return new Uint8Array([
    0x89,
    0x50,
    0x4e,
    0x47,
    0x0d,
    0x0a,
    0x1a,
    0x0a,
    ...chunk('IHDR', header),
    ...chunk('IDAT', zlibStored(raw)),
    ...chunk('IEND', new Uint8Array(0)),
  ]);
}

const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

export function base64(bytes: Uint8Array): string {
  let out = '';
  for (let i = 0; i < bytes.length; i += 3) {
    const [a = 0, b = 0, c = 0] = [bytes[i], bytes[i + 1], bytes[i + 2]];
    const n = (a << 16) | (b << 8) | c;
    out += B64[(n >>> 18) & 63]! + B64[(n >>> 12) & 63]!;
    out += i + 1 < bytes.length ? B64[(n >>> 6) & 63]! : '=';
    out += i + 2 < bytes.length ? B64[n & 63]! : '=';
  }
  return out;
}

/** The pad's strokes as an upload part (`uploadPhoto`): a PNG behind a data: URI, which both platforms' FormData send. */
export function signatureFile(strokes: readonly Stroke[], padW: number, padH: number) {
  const png = encodePng(rasterize(strokes, padW, padH), SIGN_W, SIGN_H);
  return { uri: `data:image/png;base64,${base64(png)}`, name: 'sign.png', type: 'image/png' };
}
