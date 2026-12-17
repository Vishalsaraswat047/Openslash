/**
 * Prepares the full-resolution (2048px) ring albedo maps for the OpenSlash site:
 *  - removes the third-party wordmark + icon baked into the source textures
 *  - fills the black UV gutters between texture bands (prevents mip bleeding)
 *  - keeps the original banded surface shading
 *  - lifts the near-black source map so its shading reads on a glossy graphite surface
 *
 * Outputs:
 *   assets/ring/ring_albedo_white.png  (brushed titanium / silver)
 *   assets/ring/ring_albedo_black.png  (graphite black)
 */
import sharp from 'sharp';

const SRC_WHITE = 'ring-source/mclear_Albedo_white.png';
const SRC_BLACK = 'ring-source/mclear_Albedo_black.png';
const OUT_WHITE = 'assets/ring/ring_albedo_white.png';
const OUT_BLACK = 'assets/ring/ring_albedo_black.png';

/**
 * @param {string} src
 * @param {{gutterMax:number, tol:number, symmetric:boolean}} opts
 */
async function cleanMap(src, opts) {
  const { data, info } = await sharp(src).ensureAlpha().raw().toBuffer({ resolveWithObject: true });
  const W = info.width, H = info.height, C = info.channels;
  const px = (x, y, c) => (y * W + x) * C + c;
  const lum = (x, y) => 0.299 * data[px(x, y, 0)] + 0.587 * data[px(x, y, 1)] + 0.114 * data[px(x, y, 2)];

  // ---- 1. row classification: gutter vs surface band
  const rowMean = new Float32Array(H);
  for (let y = 0; y < H; y++) { let s = 0; for (let x = 0; x < W; x++) s += lum(x, y); rowMean[y] = s / W; }
  const isGutter = new Uint8Array(H);
  for (let y = 0; y < H; y++) isGutter[y] = rowMean[y] < opts.gutterMax ? 1 : 0;

  // fill gutter rows by vertical linear interpolation between the nearest surface rows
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
      const total = sample.length;
      for (const v of sample) {
        if (opts.symmetric ? Math.abs(v - med) <= opts.tol : Math.abs(v - med) <= 24) near++;
      }
      if (near / total < 0.5) continue; // shaded rim row — leave untouched
      for (let x = 0; x < W; x++) {
        const v = lum(x, yy);
        const marked = opts.symmetric ? Math.abs(v - med) > opts.tol : v < med - opts.tol;
        if (marked) mask[idx(x, yy)] = 1;
      }
    }

    // dilate 5px to swallow the anti-aliased edges of the letters / icons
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

  return { data, W, H, C, replaced };
}

// ---- white / titanium map
const white = await cleanMap(SRC_WHITE, { gutterMax: 70, tol: 24, symmetric: false });
await sharp(white.data, { raw: { width: white.W, height: white.H, channels: white.C } })
  .removeAlpha()
  .png({ compressionLevel: 9 })
  .toFile(OUT_WHITE);

// ---- black / graphite map: clean the dark source, then lift it so the band shading survives
const black = await cleanMap(SRC_BLACK, { gutterMax: 5, tol: 3.5, symmetric: true });
await sharp(black.data, { raw: { width: black.W, height: black.H, channels: black.C } })
  .removeAlpha()
  .linear(4.2, 40)
  .png({ compressionLevel: 9 })
  .toFile(OUT_BLACK);

const sw = await sharp(OUT_WHITE).stats();
const sb = await sharp(OUT_BLACK).stats();
console.log('prepared', OUT_WHITE, '| replaced', white.replaced, 'px | mean', sw.channels.map((c) => c.mean.toFixed(1)).join('/'));
console.log('prepared', OUT_BLACK, '| replaced', black.replaced, 'px | mean', sb.channels.map((c) => c.mean.toFixed(1)).join('/'), '| max', sb.channels.map((c) => c.max).join('/'));
