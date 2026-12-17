# OpenSlash — The Personal AI Operating System

Premium, minimal single-page website for **OpenSlash**, built around a real-time 3D
smart ring. One landing page plus a dedicated contact page. No framework, no build step
required for deployment — just static files.

> **Concept testing notice:** the ring shown on the website is a virtual 3D model for
> concept testing. The physical hardware has not been built yet. The same notice is
> displayed at the top of every page.

---

## What's on the site

| # | Section | Notes |
|---|---------|-------|
| 02 | Hero | Headline, positioning, **live 3D titanium ring** (Three.js) with signal particles to OpenSlash Cloud |
| 03 | The Concept | Personal AI operating system + Ring / Cloud / App orbit diagram |
| 04 | The Ring | **Live 3D ring** with *Exploded view* toggle and **Black / Titanium finish switch**, feature list |
| 05 | How It Works | 4 steps + direct-to-cloud architecture flow (phone is never the gateway) |
| 06 | What You Can Do | 6 use-case cards with example voice commands |
| 07 | Connected Applications | Integration roadmap — every service marked **Planned** |
| 08 | Tap to Pay | Concept illustration + **Planned capability** disclosure |
| 09 | The App | 5 interactive phone mockups (HTML/CSS), notification centre as the hero screen |
| 10 | Our Vision | Closing brand statement |
| 11 | Contact | Investor / Partnership / General categories + working contact form |
| — | `contact.html` | Dedicated contact page (same form, preselects enquiry type via `?type=investment\|partnership\|integration\|general`) |

Footer includes Privacy Policy and Terms of Service dialogs.

## Structure

```
index.html              Homepage
contact.html            Contact page
css/                    base.css · sections.css · components.css
js/                     main.js · analytics.js · ring.bundle.js (Three.js scene, prebuilt)
fonts/                  Inter variable (self-hosted, latin + latin-ext)
assets/img/             OpenSlash wordmark (dark / light), favicon
assets/ring/            ring.obj + 2048px albedo maps (silver titanium & graphite black)
freepi.json             Optional FreePi Sites collection definition (enquiries inbox)
vercel.json             Vercel headers / clean URLs
src/ring.js             Source for the 3D scene (bundled with esbuild)
scripts/                Local dev server + asset preparation scripts
ring-source/            Original ring model folder (OBJ/FBX/DAE/USDZ + source textures)
```

## Local development

```bash
npm install
npm run dev            # http://localhost:4173
```

Preview-only switches: `?no3d` renders the CSS poster instead of WebGL, `?lq` forces
1× pixel ratio.

Rebuilding assets (only needed if you change the model/textures or `src/ring.js`):

```bash
npm run assets:ring    # cleans + prepares the 2048px albedo maps from ring-source/
npm run build:ring     # bundles src/ring.js -> js/ring.bundle.js
npm run assets:logo    # re-creates the transparent wordmark PNGs from the source JPEG
```

## The 3D ring

- Geometry: `assets/ring/ring.obj` (9,600 verts / 9,344 faces) from the supplied ring folder.
- Material: `MeshPhysicalMaterial` with the full-resolution albedo maps, studio environment
  via `PMREMGenerator`, ACES tone mapping. The third-party wordmark baked into the source
  texture was removed (see `scripts/prepare-ring-texture.mjs`); the black finish uses the
  source black map lifted so its surface shading reads on a glossy graphite surface.
- Two finishes: **Titanium** (silver) and **Black** (graphite). Hero shows titanium; the
  dark Ring section defaults to the fully rendered **black ring** with a switch to titanium.
- Motion: slow turntable, gentle float, drag to orbit, signal particles from ring to cloud.
  Pauses off-screen; honours `prefers-reduced-motion`; drops to 1× pixel ratio on slow GPUs;
  falls back to a CSS ring poster when WebGL is unavailable.

## Contact form

- **On FreePi Sites** (where `window.freepi.db` exists): submissions are stored in the private
  `enquiries` collection defined in `freepi.json`. Read them with the `manage_websites` data
  action or the FreePi dashboard.
- **On static hosts such as Vercel**: no database is attached, so the form opens a prefilled
  email draft to `Vishalsaraswatindia@gmail.com` (name, email, company, enquiry type, message).
- **On localhost**: the success state is simulated and nothing is stored.
- Client-side validation, honeypot spam field, accessible error messaging.

## Analytics

`js/analytics.js` pushes events (`page_view`, `contact_submit`, `cta_*`) to `window.dataLayer`
and exposes `window.openslashTrack(name, params)`. To enable GA4 on a host that allows
third-party scripts, define `window.OPENSLASH_ANALYTICS = { ga4Id: 'G-XXXXXXXXXX' }`
before `analytics.js` loads.

## Deploy to Vercel

The repository root **is** the website — no build command is needed.

1. Push this repository to GitHub (`vishalsaraswat07/Openslash`).
2. In Vercel: **Add New → Project → Import** the repository.
3. Framework preset: **Other**. Build command: leave empty. Output directory: `.` (root).
4. Deploy. `vercel.json` adds clean URLs, security headers and cache headers.
   `.vercelignore` keeps dev-only folders (`ring-source/`, `src/`, `scripts/`, …) out of the upload.

Or from the CLI: `npx vercel --prod`.

## Status & disclosures

- Top notice bar: *"Concept testing — the ring shown on this website is a virtual 3D model
  for concept testing. The physical hardware has not been built yet."*
- Ring, app, integrations and tap-to-pay are presented as in development / planned.
- Social links are placeholders (`href="#"`).
- Contact email: **Vishalsaraswatindia@gmail.com**
