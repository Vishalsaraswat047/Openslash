# Openslash Ring — mobile-app (the full OpenSlash Android app)

This is the complete Android app project from the ride folder (`apps/slash-mobile`):
the app module, the accessibility/agent library, the bundled web assistant, the build
script and the latest built APK.

## What's inside

```
mobile-app/
├── app/                      ← Android app module: MainActivity (WebView + bridge),
│                               SlashNativeBridge, AgentRunner, RingClient, TaskAlerts,
│                               assistant/ (voice, overlay, session), bundled web assets
│                               (assets/slash-assistant — including its own ring scene),
│                               resources, FCM service (src/fcm)
├── mobile-agent/             ← library: phone_* executor (accessibility tree/actions,
│                               notifications + RemoteInput, Sensitive App Guard)
├── apk/OpenSlash.apk         ← latest APK built with build-apk.ps1 (install with adb)
├── build-apk.ps1             ← zero-Gradle build (javac + d8 + aapt2 + zipalign + apksigner)
├── scripts/normalize-apk.py  ← Windows aapt2 backslash zip-entry fix
├── build.gradle.kts · settings.gradle.kts · gradle.properties   ← Gradle / Android Studio
├── local.properties.example  ← template for local builds (copy to local.properties)
└── README.md                 ← the original project README (below)
```

## Not copied from ride (by design)

These stay in `ride/apps/slash-mobile` because they are build outputs or local secrets:

- `local.properties` — holds the local OpenRouter key; use `local.properties.example`
- `build-apk/` — Gradle/aapt build intermediates, screenshots, decks
- `build-apk/slash-mobile.keystore` — signing keystore

## Install the built app

```bash
adb install --no-incremental -r apk/OpenSlash.apk
adb shell am start -n app.slash.mobile/.MainActivity
```

## Build it yourself

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1   # needs JDK 17+ and the Android SDK
```

---

# OpenSlash mobile

The bundled WebView and Android assistant use the same Supabase account
and OpenSlash backend. Ring requests run through a fixed-origin native
transport. The cloud executes tasks; Android displays their results and
captures the user's decisions. Built-in phone commands still work locally.
The optional notification listener is for reading **other apps'**
notifications. It is not required for OpenSlash task alerts.

## Layout

| Path | Role |
|---|---|
| `app/` | Android app module: `MainActivity` (WebView + appassets intercept), `SlashNativeBridge`, `AgentRunner`, bundled web assets |
| `mobile-agent/` | Library: `phone_*` executor (accessibility tree/actions, notifications/RemoteInput, Sensitive App Guard) |
| `build-apk.ps1` | Zero-Gradle build → `build-apk/OpenSlash.apk` (javac + d8 + aapt2 + zipalign + apksigner) |
| `scripts/normalize-apk.py` | Zip entry-name normalization (Windows aapt2 backslash fix) |
| `settings.gradle.kts` | Gradle project for Android Studio (`:app`, `:mobile-agent`) |

## Build and install

Build the current web bundle first, from the repository root:

```powershell
pnpm --filter @ride/slash-assistant build:web
Set-Location apps/slash-mobile
```

The framework-only build includes authenticated background catch-up via
JobScheduler. This is **not** instant push: Android decides when to run
the network-constrained periodic job. Missed and offline events remain
available on the next foreground sync.

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1   # JDK17+ JAVA_HOME + Android SDK
adb install --no-incremental -r build-apk\OpenSlash.apk
adb shell am start -n app.slash.mobile/.MainActivity
```

## Firebase push build

Use the existing Firebase project for `app.slash.mobile`. Put its Android
configuration in `app/google-services.json` (ignored by Git), sync Gradle,
and build `:app:assembleDebug` or an appropriately signed release in Android
Studio. Only this configured Gradle build includes Firebase Messaging.
Keep the Firebase service account, AI keys and all other service credentials
on the backend; do not put them in the Android project. The optional
`local.properties` overrides are `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`
and `BACKEND_URL`. Remote hosts must use HTTPS.

On sign-in grant Android notification permission. After registration the
server must send **data-only** messages containing the target installation's
`deviceId`, Supabase `userId`, `notificationId`, `taskId`, `kind`, `title`
and `body`. The native service rejects messages for a different account
or installation. The foreground app receives an `openslash:sync` event;
when backgrounded, tapping the alert routes to the task. Android alerts
never approve an operation. Sign-out clears registration locally and
attempts to revoke the device's push token and Supabase session remotely.

Verify a new task while foregrounded, while backgrounded and after swiping
away the activity. Test a push tap on both a running and cold activity;
check that a repeat delivery doesn't create a second card. Also test
denied permissions, sign-out/account switching and offline reconnect.
Force-stopping an Android app is different from closing its activity;
Android may suppress jobs and FCM until the next launch.
