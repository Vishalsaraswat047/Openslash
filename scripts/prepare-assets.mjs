import sharp from 'sharp';
import fs from 'fs';
const src = 'assets/img/logo-source.jpeg';
const meta = await sharp(src).metadata();
console.log('logo', meta.width, meta.height, meta.format);
// Trim white border
const trimmed = await sharp(src).trim({ threshold: 12 }).toBuffer({ resolveWithObject: true });
console.log('trimmed', trimmed.info.width, trimmed.info.height);
const w = trimmed.info.width, h = trimmed.info.height;
// Create transparent black wordmark (and white variant)
const rgba = await sharp(trimmed.data).ensureAlpha().raw().toBuffer({ resolveWithObject: true });
const { data, info } = rgba;
function make(color, out){
  const buf = Buffer.from(data);
  for (let i=0;i<buf.length;i+=4){
    const r=buf[i],g=buf[i+1],b=buf[i+2];
    const lum = 0.2126*r+0.7152*g+0.0722*b;
    // alpha: how dark the pixel is (white -> 0, black -> 255)
    let a = Math.round(255 - lum);
    // Slightly sharpen alpha curve to clean JPEG haze
    a = Math.max(0, Math.min(255, Math.round((a-28) * 255/200)));
    buf[i]=color[0]; buf[i+1]=color[1]; buf[i+2]=color[2]; buf[i+3]=a;
  }
  return sharp(buf, {raw:{width:info.width,height:info.height,channels:4}}).resize({height: 96}).png({compressionLevel:9}).toFile(out);
}
await make([17,17,21], 'assets/img/openslash-logo.png');
await make([245,245,247], 'assets/img/openslash-logo-light.png');
console.log('done');
// Also make favicon: a slash glyph in lavender rounded square
const fav = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect width="64" height="64" rx="16" fill="#0E0E11"/><path d="M38 14 L26 50" stroke="#8F84FF" stroke-width="7" stroke-linecap="round"/></svg>`;
fs.writeFileSync('assets/img/favicon.svg', fav);
// JPG preview of icon? Also create apple-touch placeholder not needed.
