# OpenSlash Ring — Virtual Ring (3D)

Everything needed to run the virtual OpenSlash Ring: a live, interactive Three.js model that
works on its own, outside the website.

## Files

```
virtual-ring/
├── index.html                    ← the viewer page (ring stage + signal view)
├── css/ring.css                  ← styles for this page only
├── js/ring.bundle.js             ← pre-built 3D engine (Three.js + the ring scene)
├── src/ring.js                   ← source of the 3D scene (for reference / rebuilding)
├── assets/ring/ring.obj          ← ring geometry (the 3D model itself)
├── assets/ring/ring_albedo_white.png   ← titanium finish texture
├── assets/ring/ring_albedo_black.png   ← graphite black finish texture
├── assets/img/                   ← OpenSlash logo + favicon
└── fonts/                        ← Inter (self-hosted)
```

## Run it

The 3D model is loaded with `fetch()`, so it must be served over `http://` (opening
`index.html` straight from disk blocks loading `ring.obj`).

From the parent folder (`Openslash Ring`):

```bash
node scripts/serve.mjs 4173
# then open http://localhost:4173/virtual-ring/
```

Or with the `virtual-ring` folder as the server root:

```bash
cd virtual-ring
npx serve .
```

## What it does

- Drag the ring to rotate it.
- **Black / Titanium** switches the shell finish and the studio lighting it reflects.
- **Exploded view** separates the five functional layers (shell, touch & sensor layer,
  connectivity hardware, battery cell, haptic core) and lights up the legend.
- The lower **Signal view** is the second live scene: the ring sending its signal directly
  to OpenSlash Cloud.

The ring is a virtual model for concept testing — the physical hardware has not been built yet.
