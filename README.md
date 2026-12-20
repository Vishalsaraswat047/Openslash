# Openslash Ring

The OpenSlash project in one tidy folder. Three clearly separated parts, each taken from
its real source and able to run on its own:

```
Openslash Ring/
│
├── index.html · contact.html · css/ · js/ · fonts/ · assets/     ← the OpenSlash website
│   (live at https://openslash.vercel.app)
│
├── virtual-ring/          ← the REAL virtual ring web app (from ride, served on Render)
│   ├── index.html · style.css · app.js · ring3d.js
│   ├── assets/ring.obj + PBR maps (albedo, roughness, metalness, normal, occlusion)
│   ├── assets/three/      (three.module.js + OBJLoader, RoomEnvironment)
│   └── README.md
│   live at https://openslash-backend-2en2.onrender.com/ring
│   and    https://openslash.vercel.app/virtual-ring
│
└── mobile-app/            ← the FULL OpenSlash Android app (from ride/apps/slash-mobile)
    ├── app/               (MainActivity, native bridge, assistant, bundled web assets, res)
    ├── mobile-agent/      (accessibility / phone automation library)
    ├── apk/OpenSlash.apk  (latest built APK)
    ├── build-apk.ps1 · scripts/normalize-apk.py
    ├── build.gradle.kts · settings.gradle.kts · gradle.properties
    ├── local.properties.example
    └── README.md
```

## The three parts

| Part | Folder | What it is |
| --- | --- | --- |
| **OpenSlash website** | `/` | The full company website — home page, 3D hero, concept, the ring, how it works, use cases, integrations, tap to pay, app, vision, team and contact page. |
| **Virtual ring** | `virtual-ring/` | The real virtual ring web app from ride (`apps/backend/src/ring/web`) — the exact app the backend serves at `/ring` on Render: live 3D ring, tap-to-talk / type commands, pairing with the OpenSlash app, tasks and approvals. |
| **Mobile app** | `mobile-app/` | The complete OpenSlash Android app from ride (`apps/slash-mobile`) — Android project, native bridge, assistant, phone-agent library, build script and the latest built APK. |

## Run the website and the ring locally

The ring app uses ES modules + `fetch`, so serve the folder over `http://`:

```bash
node scripts/serve.mjs 4173
```

Then open:

- Website — http://localhost:4173/
- Virtual ring — http://localhost:4173/virtual-ring/ (talks to the Render backend)
- Android app — install `mobile-app/apk/OpenSlash.apk` (or build it from source)

No install step is needed for the website or the ring (the server uses only Node's
built-in modules).

## Notes

- The ring is a **virtual model for concept testing** — the physical hardware has not been
  built yet.
- The virtual ring pairs with the OpenSlash phone app: open the app → ring card →
  *Pair virtual ring* → type the six-digit code (expires after 5 minutes).
- Secrets are deliberately not in this folder: the Android app's `local.properties`
  (API key), signing keystore and build outputs stay in `ride/apps/slash-mobile`.
  Use `mobile-app/local.properties.example` as a template.
- Contact email: `Vishalsaraswatindia@gmail.com`
- Deploying the website: static, no build step — Vercel preset **Other**, empty build
  command, output directory `.` (root `vercel.json`). The Android app folder is excluded
  from the deployment via `.vercelignore`.
