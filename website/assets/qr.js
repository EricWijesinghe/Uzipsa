// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// A QR code for one short link, drawn as SVG in the visitor's browser (the address differs per install, so it cannot be
// a file made once). Byte mode, error level L, versions 1-5: up to 106 bytes, one Reed-Solomon block, no version field.
// Loaded only on wide screens by site.js (the download section's "scan with your phone" code). No other site is asked.

const DATA = [0, 19, 34, 55, 80, 108]; // data codewords per version at level L
const EC = [0, 7, 10, 15, 20, 26]; // error-correction codewords per version at level L
const MAX_VERSION = 5;

function gfMul(x, y) {
  let z = 0;
  for (let i = 7; i >= 0; i--) {
    z = (z << 1) ^ ((z >>> 7) * 0x11d);
    z ^= ((y >>> i) & 1) * x;
  }
  return z;
}

function rsRemainder(data, degree) {
  const div = new Array(degree).fill(0);
  div[degree - 1] = 1;
  let root = 1;
  for (let i = 0; i < degree; i++) {
    for (let j = 0; j < degree; j++) {
      div[j] = gfMul(div[j], root);
      if (j + 1 < degree) div[j] ^= div[j + 1];
    }
    root = gfMul(root, 2);
  }
  const out = new Array(degree).fill(0);
  for (const b of data) {
    const f = b ^ out.shift();
    out.push(0);
    div.forEach((c, i) => { out[i] ^= gfMul(c, f); });
  }
  return out;
}

function codewords(bytes, ver) {
  const bits = [];
  const put = (v, n) => { for (let i = n - 1; i >= 0; i--) bits.push((v >>> i) & 1); };
  put(4, 4); // byte mode
  put(bytes.length, 8);
  bytes.forEach((b) => put(b, 8));
  const cap = DATA[ver] * 8;
  put(0, Math.min(4, cap - bits.length));
  while (bits.length % 8) bits.push(0);
  const data = [];
  for (let i = 0; i < bits.length; i += 8) data.push(bits.slice(i, i + 8).reduce((a, b) => (a << 1) | b, 0));
  for (let pad = 0xec; data.length < DATA[ver]; pad ^= 0xec ^ 0x11) data.push(pad);
  return data.concat(rsRemainder(data, EC[ver]));
}

const MASKS = [
  (x, y) => (x + y) % 2, (x, y) => y % 2, (x) => x % 3, (x, y) => (x + y) % 3,
  (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2, (x, y) => ((x * y) % 2) + ((x * y) % 3),
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2, (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2,
];

function baseGrid(ver) {
  const size = 17 + 4 * ver;
  const dark = Array.from({ length: size }, () => new Array(size).fill(false));
  const fixed = Array.from({ length: size }, () => new Array(size).fill(false));
  const set = (x, y, v) => { dark[y][x] = v; fixed[y][x] = true; };
  for (let i = 0; i < size; i++) { set(6, i, i % 2 === 0); set(i, 6, i % 2 === 0); }
  for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]]) {
    for (let dy = -4; dy <= 4; dy++) {
      for (let dx = -4; dx <= 4; dx++) {
        const x = cx + dx, y = cy + dy, d = Math.max(Math.abs(dx), Math.abs(dy));
        if (x >= 0 && x < size && y >= 0 && y < size) set(x, y, d !== 2 && d !== 4);
      }
    }
  }
  if (ver > 1) {
    const p = 4 * ver + 10; // the single alignment pattern of versions 2-6
    for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++) set(p + dx, p + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
  }
  format(set, size, 0); // reserve the format areas; the real bits go in per mask
  return { size, dark, fixed };
}

function format(set, size, mask) {
  const data = (1 << 3) | mask; // level L = 01
  let rem = data;
  for (let i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
  const bits = ((data << 10) | rem) ^ 0x5412;
  const bit = (i) => ((bits >>> i) & 1) === 1;
  for (let i = 0; i <= 5; i++) set(8, i, bit(i));
  set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8));
  for (let i = 9; i < 15; i++) set(14 - i, 8, bit(i));
  for (let i = 0; i < 8; i++) set(size - 1 - i, 8, bit(i));
  for (let i = 8; i < 15; i++) set(8, size - 15 + i, bit(i));
  set(8, size - 8, true);
}

function place(grid, words) {
  const { size, dark, fixed } = grid;
  let i = 0;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let vert = 0; vert < size; vert++) {
      for (let j = 0; j < 2; j++) {
        const x = right - j, y = ((right + 1) & 2) === 0 ? size - 1 - vert : vert;
        if (!fixed[y][x] && i < words.length * 8) { dark[y][x] = ((words[i >>> 3] >>> (7 - (i & 7))) & 1) === 1; i++; }
      }
    }
  }
}

function masked(grid, m) {
  const { size, fixed } = grid;
  const dark = grid.dark.map((row, y) => row.map((v, x) => (fixed[y][x] || MASKS[m](x, y) !== 0 ? v : !v)));
  format((x, y, v) => { dark[y][x] = v; }, size, m);
  return dark;
}

// shortcut: runs, 2x2 blocks and balance only (no finder-lookalike rule); any mask decodes, this just avoids the worst.
function penalty(dark) {
  const n = dark.length;
  let score = 0, black = 0;
  for (let a = 0; a < n; a++) {
    let runRow = 1, runCol = 1;
    for (let b = 0; b < n; b++) {
      if (dark[a][b]) black++;
      if (b > 0) {
        runRow = dark[a][b] === dark[a][b - 1] ? runRow + 1 : 1;
        runCol = dark[b][a] === dark[b - 1][a] ? runCol + 1 : 1;
        if (runRow === 5) score += 3; else if (runRow > 5) score++;
        if (runCol === 5) score += 3; else if (runCol > 5) score++;
      }
      if (a > 0 && b > 0 && dark[a][b] === dark[a - 1][b] && dark[a][b] === dark[a][b - 1] && dark[a][b] === dark[a - 1][b - 1]) score += 3;
    }
  }
  return score + Math.floor(Math.abs(black * 20 - n * n * 10) / (n * n)) * 10;
}

/** The QR matrix (rows of booleans, true = dark) for `text`; throws if it is longer than version 5 holds. */
export function qrMatrix(text, mask = -1) {
  const bytes = [...new TextEncoder().encode(text)];
  const ver = DATA.findIndex((d, v) => v > 0 && d - 2 >= bytes.length);
  if (ver < 1 || ver > MAX_VERSION) throw new Error('qr: text too long');
  const grid = baseGrid(ver);
  place(grid, codewords(bytes, ver));
  if (mask >= 0) return masked(grid, mask);
  return MASKS.map((_, m) => masked(grid, m)).reduce((best, d) => (penalty(d) < penalty(best) ? d : best));
}

/** The QR code as an SVG string with a two-module light margin, sized by its container. */
export function qrSvg(text) {
  const dark = qrMatrix(text);
  const n = dark.length + 4;
  let d = '';
  dark.forEach((row, y) => row.forEach((v, x) => { if (v) d += `M${x + 2} ${y + 2}h1v1h-1z`; }));
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${n} ${n}" shape-rendering="crispEdges" aria-hidden="true">`
    + `<rect width="${n}" height="${n}" fill="#fff"/><path fill="#111827" d="${d}"/></svg>`;
}
