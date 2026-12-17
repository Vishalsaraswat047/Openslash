/**
 * Prepares the full-resolution ring albedo (2048px) for the OpenSlash site:
 *  - removes the third-party wordmark + icon baked into the texture
 *  - fills the black UV gutters between texture bands (prevents mip bleeding)
 *  - keeps the original banded surface shading
 * Output: assets/ring/ring_albedo_white.png
 */
import sharp from 'sharp';

const SRC = 'ring-source/mclear_Albedo_white.png';
const OUT = 'assets/ring/ring_albedo_white.png';
const DARK_OUT = 'assets/ring/ring_albedo_black.png';

const { data, info } = await sharp(SRC).ensureAlpha().raw().toBuffer({ resolveWithObject: true });
const W = info.width, H = info.height, C = info.channels;
const px = (x, y, c) => (y * W + x) * C + c;
const lum = (x, y) => 0.299 * data[px(x, y, 0)] + 0.587 * data[px(x, y, 1)] + 0.114 * data[px(x, y, 2)];

// ---- 1. row classification: gutter (black) vs surface band
const rowMean = new Float32Array(H);
for (let y = 0; y < H; y++) { let s = 0; for (let x = 0; x < W; x++) s += lum(x, y); rowMean[y] = s / W; }
const isGutter = new Uint8Array(H);
for (let y = 0; y < H; y++) isGutter[y] = rowMean[y] < 70 ? 1 : 0;

// fill gutter rows by vertical linear interpolation between nearest surface rows
let y = 0;
while (y < H) {
  if (!isGutter[y]) { y++; continue; }
  let a = y - 1; while (a >= 0 && isGutter[a]) a--;
  let b = y; while (b < H && isGutter[b]) b++;
  const top = a >= 0 ? a : -1, bot = b < H ? b : -1;
  for (let yy = y; yy < b; yy++) {
    for (let x = 0; x < W; x++) {
      let r, g, bl;
      if (top >= 0 && bot >= 0) {
        const t = (yy - top) / (bot - top);
        r = data[px(x, top, 0)] * (1 - t) + data[px(x, bot, 0)] * t;
        g = data[px(x, top, 1)] * (1 - t) + data[px(x, bot, 1)] * t;
        bl = data[px(x, top, 2)] * (1 - t) + data[px(x, bot, 2)] * t;
      } else if (top >= 0) { r = data[px(x, top, 0)]; g = data[px(x, top, 1)]; bl = data[px(x, top, 2)]; }
      else { r = data[px(x, bot, 0)]; g = data[px(x, bot, 1)]; bl = data[px(x, bot, 2)]; }
      const i = px(x, yy, 0);
      data[i] = r; data[i + 1] = g; data[i + 2] = bl; data[i + 3] = 255;
    }
  }
  y = b;
}

// ---- 2. remove baked wordmark / icon marks inside surface bands
// Each row's background is its median luminance; marks are pixels clearly darker than that.
let replaced = 0;

function cleanBand(r0, r1) {
  const h = r1 - r0 + 1;
  const mask = new Uint8Array(W * h);
  const idx = (x, yy) => (yy - r0) * W + x;

  for (let yy = r0; yy <= r1; yy++) {
    const sample = [];
    for (let x = 0; x < W; x += 3) sample.push(lum(x, yy));
    sample.sort((a, b) => a - b);
    const med = sample[sample.length >> 1];
    let near = 0;
    const total = Math.ceil(W / 3);
    for (const v of sample) if (Math.abs(v - med) <= 24) near++;
    if (near / total < 0.5) continue; // shaded rim row — leave untouched
    const t = med - 24;
    for (let x = 0; x < W; x++) if (lum(x, yy) < t) mask[idx(x, yy)] = 1;
  }

  // dilate 5px to swallow the anti-aliased edges of the letters
  for (let pass = 0; pass < 5; pass++) {
    const copy = mask.slice();
    for (let yy = r0; yy <= r1; yy++) {
      for (let x = 0; x < W; x++) {
        if (copy[idx(x, yy)]) continue;
        if ((x > 0 && copy[idx(x - 1, yy)]) || (x < W - 1 && copy[idx(x + 1, yy)]) ||
            (yy > r0 && copy[idx(x, yy - 1)]) || (yy < r1 && copy[idx(x, yy + 1)])) mask[idx(x, yy)] = 1;
      }
    }
  }

  // horizontal interpolation of masked runs from the surrounding clean pixels
  for (let yy = r0; yy <= r1; yy++) {
    let x = 0;
    while (x < W) {
      if (!mask[idx(x, yy)]) { x++; continue; }
      const x0 = x; while (x < W && mask[idx(x, yy)]) x++;
      const x1 = x - 1;
      let l = x0 - 1; while (l >= 0 && mask[idx(l, yy)]) l--;
      let r = x1 + 1; while (r < W && mask[idx(r, yy)]) r++;
      for (let xx = x0; xx <= x1; xx++) {
        let pr, pg, pb;
        if (l >= 0 && r < W) {
          const t = (xx - l) / (r - l);
          pr = data[px(l, yy, 0)] * (1 - t) + data[px(r, yy, 0)] * t;
          pg = data[px(l, yy, 1)] * (1 - t) + data[px(r, yy, 1)] * t;
          pb = data[px(l, yy, 2)] * (1 - t) + data[px(r, yy, 2)] * t;
        } else if (l >= 0) { pr = data[px(l, yy, 0)]; pg = data[px(l, yy, 1)]; pb = data[px(l, yy, 2)]; }
        else { pr = data[px(r, yy, 0)]; pg = data[px(r, yy, 1)]; pb = data[px(r, yy, 2)]; }
        const i = px(xx, yy, 0);
        data[i] = pr; data[i + 1] = pg; data[i + 2] = pb; data[i + 3] = 255;
        replaced++;
      }
    }
  }
}

// surface bands = runs of non-gutter rows taller than 40px
y = 0;
while (y < H) {
  if (isGutter[y]) { y++; continue; }
  let e = y; while (e < H && !isGutter[e]) e++;
  if (e - y >= 40) cleanBand(y, e - 1);
  y = e;
}

await sharp(data, { raw: { width: W, height: H, channels: C } })
  .removeAlpha()
  .png({ compressionLevel: 9 })
  .toFile(OUT);

// black finish: the source map is almost flat black (max 35/255); lift it so the band
// shading stays visible on a glossy graphite-black surface
await sharp('ring-source/mclear_Albedo_black.png')
  .removeAlpha()
  .linear(2.5, 8)
  .png({ compressionLevel: 9 })
  .toFile(DARK_OUT);
const stDark = await sharp(DARK_OUT).stats();
console.log('prepared', DARK_OUT, '| mean', stDark.channels.map((c) => c.mean.toFixed(1)).join('/'), '| max', stDark.channels.map((c) => c.max).join('/'));

const st = await sharp(OUT).stats();
console.log('cleaned', OUT, '| replaced', replaced, 'px | mean', st.channels.map((c) => c.mean.toFixed(1)).join('/'), '| min', st.channels.map((c) => c.min).join('/'), '| max', st.channels.map((c) => c.max).join('/'));
