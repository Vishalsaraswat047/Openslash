# Openslash Ring

The OpenSlash project in one tidy folder. Three clearly separated parts, each able to run on
its own:

```
Openslash Ring/
│
├── index.html · contact.html · css/ · js/ · fonts/ · assets/     ← the OpenSlash website
│
├── virtual-ring/          ← ONLY the virtual 3D ring (live Three.js viewer)
│   ├── index.html
│   ├── css/ring.css
│   ├── js/ring.bundle.js          (pre-built 3D engine)
│   ├── src/ring.js                (3D scene source)
│   └── assets/ring/               (ring.obj + black / titanium textures)
│
└── mobile-app/            ← ONLY the mobile application concept screens
    ├── index.html
    ├── css/app.css
    └── assets/img/openslash-logo.png
```

Everything else (node_modules, build sources, raw downloads, screenshots, test scripts) is
not part of this folder anymore.

## The three parts

| Part | Folder | What it is |
| --- | --- | --- |
| **OpenSlash website** | `/` | The full company website — home page, 3D hero, concept, the ring, how it works, use cases, integrations, tap to pay, app, vision, team and contact page. This is what `openslash.vercel.app` serves. |
| **Virtual ring** | `virtual-ring/` | A standalone viewer for the 3D ring only: drag to rotate, Black / Titanium finish switch, exploded view of the five layers, plus the live signal-to-cloud scene. |
| **Mobile app** | `mobile-app/` | A standalone page showing the five OpenSlash app concept screens: Home, Notification centre, Task details, Connected apps and Ring management. |

The website uses the same ring and the same app screens inside its sections (04 · The Ring
and 09 · The OpenSlash App); the two folders simply make those pieces available on their own.

## Run it locally

The 3D ring loads its model with `fetch()`, so serve the folder over `http://`:

```bash
node scripts/serve.mjs 4173
```

Then open:

- Website — http://localhost:4173/
- Virtual ring — http://localhost:4173/virtual-ring/
- Mobile app — http://localhost:4173/mobile-app/

No install step is needed (the server uses only Node's built-in modules).

## Notes

- The ring is a **virtual model for concept testing** — the physical hardware has not been
  built yet. This is stated on the website, on the ring viewer and in the app screens.
- Contact email: `Vishalsaraswatindia@gmail.com`
- Deploying: static site, no build step — Vercel preset **Other**, empty build command,
  output directory `.` (the root `vercel.json` holds the same settings as before).
