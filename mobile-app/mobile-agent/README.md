# OpenSlash mobile-agent (on-device phone executor)

The Android side of OpenMES's **phone-control lane**. Implements the exact
13-tool DroidPod contract (`phone_status` … `phone_reply_notification`) with
the tri-state outcome (`sent` / `not_sent` / `unknown`), generation-scoped
`node_id`s, settled-tree returns and the Sensitive App Guard.

## Why this exists

The original Kotlin Slash shell source was lost (only compiled APKs remain —
see `SLASH_MOBILE_STATUS_REPORT.md` audit in `docs/OPENMES_MOBILE_DROIDPOD.md`).
This module is a clean, framework-only Java implementation (no AndroidX deps)
of the services the shell needs, modeled on DroidPod's proven design (MIT).

## Files

| File | Role |
|---|---|
| `automation/SlashAccessibilityService.java` | Screen capture, click/type/scroll/wait/global, screenshot (API 30+), one-input lock, `last_actions` journal |
| `automation/ScreenSnapshot.java` | Compact tree rendering (`[7001] Class "text" #res_id flags [l,t,r,b]`) |
| `automation/ActionOutcome.java` | `sent/not_sent/unknown` + stable error codes |
| `automation/SlashNotificationListenerService.java` | Notification history (200), RemoteInput inline replies, operation_id idempotency, 60s duplicate guard, ack latch |
| `automation/SlashPhoneBridge.java` | `call(tool, argsJson) -> verdict+screen text` — the single dispatch the shell/MCP transport invokes |

## Merge into the rebuilt Slash app

1. Copy `src/main/java/app/slash/mobile/automation/` into the app module
   (package `app.slash.mobile.automation` — adjust if the shell uses another root).
2. Merge `src/main/AndroidManifest.xml` services/permissions into the app
   manifest (keep `allowBackup="false"`).
3. Copy `src/main/res/xml/slash_accessibility_service_config.xml` and
   `src/main/res/values/strings.xml`.
4. Call `SlashPhoneBridge.call("phone_status", "{}")` from the shell's
   existing `@JavascriptInterface` bridge (method name e.g. `phoneCall`) or
   from an embedded MCP server. The TS side is `@ride/mobile-execution`.

## User setup (one-time, on the phone)

1. Install the Slash APK.
2. Settings → Accessibility → **OpenSlash phone control** → ON.
3. Settings → Notifications → Device & app notifications → **OpenSlash** → ON.
4. Battery → unrestricted for OpenSlash (else Android kills the service).
5. Android 13+: if the toggle is greyed out, App info → ⋮ → *Allow restricted settings* first.

## Verified vs not

- TS contract side (`@ride/mobile-execution`) is unit-tested against a fake
  phone server (`packages/mobile-execution/test/`, 3/3 pass).
- This Java module **compiles clean** against SDK 34 `android.jar`
  (`javac -cp android.jar`, JDK 21 — only the intentional FULL_WAKE_LOCK
  deprecation note remains).
- **Built into OpenSlash.apk and verified on emulator `slash_pixel`**
  (2026-12-14): accessibility service bound (capabilities=161), tasks
  executed end-to-end from the chat UI (`List apps`, `Read my
  notifications`, `Open Settings` → Settings foreground). Real-device
  testing (OEM battery policies, per-app RemoteInput variance) still
  recommended. Build: `../build-apk.ps1`; see
  `docs/OPENMES_MOBILE_DROIDPOD.md`.
