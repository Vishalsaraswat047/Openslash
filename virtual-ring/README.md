# Openslash Ring — virtual-ring (the real OpenSlash Ring web app)

This is the **actual virtual ring web app** from the ride project
(`apps/backend/src/ring/web`) — the exact files the OpenSlash backend serves at

**https://openslash-backend-2en2.onrender.com/ring** (live on Render).

## What's inside

```
virtual-ring/
├── index.html          ← the page (ring stage, pairing panel, simulator panel)
├── style.css
├── app.js              ← app logic: mic/text commands, pairing, tasks, approvals
├── ring3d.js           ← Three.js layer: renders the ring model + PBR maps
├── assets/
│   ├── ring.obj        ← ring geometry
│   ├── albedo.png · roughness.png · metalness.png · normal.png · occlusion.png
│   └── three/          ← three.module.js + addons (OBJLoader, RoomEnvironment)
└── README.md
```

## What it does

- Live 3D render of the OpenSlash Ring (WebGL / Three.js) — tap the ring to talk, tap
  again to send, or type a command.
- Tasks run in the cloud: routine ones right away, payments wait for your approval.
- **Pair with OpenSlash**: open the OpenSlash app on your phone → ring card →
  *Pair virtual ring* → type the six-digit code here (codes expire after 5 minutes).
- **Dev** panel: simulator controls, battery, haptics, cloud health, event log.

## Run it

No build step. It uses ES modules + `fetch`, so open it through a local server:

```bash
# from the "Openslash Ring" folder
node scripts/serve.mjs 4173
# → http://localhost:4173/virtual-ring/
```

or deploy it as static files (it is also live at https://openslash.vercel.app/virtual-ring).

## How this copy differs from the file served on Render

The Render backend serves the page at `/ring` and answers `/api/ring/*` on the same
origin. This copy is hosted elsewhere, so three lines were adapted (everything else is
identical to the ride source):

1. `index.html` — the page resolves its own folder (works at `/virtual-ring`,
   `/virtual-ring/` or `.../index.html`) and loads the stylesheet, the `three` import map,
   `ring3d.js` and `app.js` from it.
2. `ring3d.js` — the model/texture URLs are resolved from the module's own URL
   (`assets/ring.obj`, `assets/*.png`) instead of `/ring/assets/...`.
3. `app.js` — `cloudBase` defaults to `https://openslash-backend-2en2.onrender.com`
   (the live backend; its `/ring/config` returns the same `backendUrl`) and the health
   check uses that base. The backend allows cross-origin calls from
   `https://openslash.vercel.app` and `http://localhost:*`.

The ring is a virtual model for concept testing — the physical hardware has not been built yet.
