# OpenSlash — engineering handoff & verification record

Scope: OpenSlash backend (`Ride-IDE-Main`, branch `render-deploy`, live at
`https://openslash-backend-2en2.onrender.com`), Android app (`Openslash Ring`,
`mobile-app/apk/OpenSlash.apk`, 0.2.74 / versionCode 80), virtual ring
(`/ring` and `virtual-ring/`) and website. Mobile UI layout/CSS is unchanged.

This is a working record, not a claim that all 126 cases in the QA handoff are
complete. Unrun and blocked items are listed honestly below.

## 1. First-release workflows

### W1 — Ring asks "When is my first meeting today?" (read)

Implemented:
- Read-only intent guard: schedule/calendar/inbox/tasks/files questions can only
  call GET/read actions; writes are stripped, and a deterministic fallback reads
  the connected calendar even if the model returns no tool.
- `google_calendar.list_events` automatically receives the user's local day
  range (today / tomorrow / next 7 days) and time zone.
- First-meeting phrasing answers directly, e.g.
  `Your first meeting is at 10:00 AM — Team stand-up. (Source: Google Calendar · 3 events in total)`.
- Read results become `calendar_schedule` / `mail_list` / `tasks_list`
  notifications; the app shows "Your schedule" (never "Meeting scheduled"), with
  the digest and source in the existing card layout.
- Ring haptic: virtual ring plays the `done`/`notify` haptic on verified task
  completion and cloud notifications.

Offline/background delivery: the phone's `NotificationSyncJob` polls
`/api/ring/notifications` every 15 minutes and posts Android notifications.
`TaskAlerts` sync does not require the WebView to be open.

### W2 — Calendar change review (approve once / decline)

Implemented:
- Policy: calendar create/update/delete and email/chat sends now pause at
  `waiting_for_approval` with a server-generated review; reads never pause.
- Decision endpoint (`POST /api/ring/tasks/{id}/approval`) is transactional:
  verifies owner, pending approval id and state, records one decision, then
  dispatches once on approval. Identical/stale replays get 409.
- Approval notification type is `calendar_approval` / `message_approval`; the
  existing Android card shows Allow once / Decline and then the verified result
  (`Scheduled on Google Calendar: …` or the failure reason).
- Feature flags: `OS_FLAG_CALENDAR_REVIEW`, `OS_FLAG_MAIL_REVIEW`,
  `OS_FLAG_CALENDAR_WRITE`, `OS_FLAG_MAIL_SEND` (defaults on). Setting a flag to
  `0` makes the action fail closed (`FEATURE_DISABLED`) before dispatch.
  Flags are reported in `/health`.

## 2. Also delivered

- **Automatic morning briefing**: backend sweep every 5 minutes per user, local
  time from the last command context (default Asia/Kolkata). 07:30–12:00 sends
  **AI Daily Briefing** (today's calendar, important unread email, open tasks,
  ring approvals/failures/completed); 21:00+ sends **Daily Summary** (completed
  tasks, open tasks, approvals, tomorrow's calendar). Saved to cloud
  notifications (kind `briefing`, types `daily_briefing` / `daily_summary`) and
  delivered by the Android background sync even when the app is closed.
  Deduped per local day; the app skips writing a local duplicate.
- **Proactive alerts (in-app)**: weather rain/heat/cold, event starting within
  30 minutes, important mail; quiet-hours aware, deduped.
- **Voice/typed intents (local-first)**: brief me, weather, schedule today or
  tomorrow, important emails, approvals, my day, plan my day, summary,
  headlines, add/complete/list tasks; other requests fall through to the cloud
  assistant.
- **On-device signals**: IP city → Open-Meteo weather, public headlines and
  Wikipedia feature, connected-app reads through `/api/connectors/execute`
  (Google Calendar, Gmail, Todoist/Google Tasks).

## 3. Commands actually run (latest build)

| Check | Command | Result |
| --- | --- | --- |
| Backend typecheck | `tsc --noEmit -p apps/backend/tsconfig.json` | pass |
| Read intent classifier | tsx harness, 26 cases | pass |
| Read digest (calendar/mail/tasks) | tsx harness | pass |
| First-meeting wording | tsx harness | `Your first meeting is at 10:00 AM — Team stand-up. (Source: Google Calendar · 3 events in total)` |
| Review policy matrix | tsx harness, 8 cases | pass (calendar/message writes reviewed; reads not) |
| App typecheck | `tsc -p tsconfig.web.json --noEmit` | pass |
| App browser regression | Playwright (Chromium 390×844) | pass, 0 page/console errors |
| Read-card rendering | Playwright with simulated cloud task | "Your schedule", digest, no Meet/time zone rows |
| Cloud-briefing dedupe | Playwright with seeded cloud briefing | 1 briefing card, no duplicate |
| Website + contact + virtual ring | Playwright load | 0 errors, 0 failed requests |
| Live backend deploy | `GET /health` | `features: ["ring-read-digest","ring-read-guard-2","morning-briefings","calendar-review"]` |
| Android install | `adb install -r`, launch, logcat | 0.2.74 installed, no JS errors |

## 4. Status vs. handoff areas (honest)

| Area | Status | Note |
| --- | --- | --- |
| ACC account lifecycle | Partial | Existing Supabase sign-in/out + session; no explicit recovery export/deletion UI workflows implemented here. |
| RNG ring connection | Partial | Virtual ring pairing + device auth works; physical ring/epoch/claim-proof blocked on hardware. |
| VOI touch/voice/haptics | Partial | Simulated ring haptics + Android dictation; physical capture/audio metrics blocked. |
| INT intent | Implemented (core) | Read-only guard, local dates, plan validation; multi-step follow-ups via cloud assistant. |
| CON connected accounts | Implemented (existing) | Connections screen + hosted lanes; partial-consent/region matrix unrun. |
| AM morning briefing | Implemented (cloud + local) | Automated morning/evening cards verified by code/tests; live 07:30 delivery not observed in real time. |
| MAIL inbox intelligence | Partial | Important-mail digest/alerts; drafts/reply review not implemented end-to-end. |
| MSG messaging | Partial | Connector sends exist and now require review; per-channel sandbox tests unrun. |
| CAL calendar | Implemented (read + reviewed write) | Digest + review flow implemented; live provider write/race tests need test calendar. |
| DAY afternoon/evening | Partial | Daily Summary covers evening; unfinished-task move preview not implemented. |
| CTX weather/route | Partial | Weather available in on-device intelligence; traffic/geofence not implemented. |
| RES dining / TRV travel | Existing cloud connectors only | No partner sandbox credentials; writes remain gated by existing approval policy. |
| DOC files/tasks | Existing cloud tools | Not separately audited here. |
| BUY shopping/payments | Existing approval flow | Strict approval + provider result already in place; sandbox tests unrun. |
| MEM memory | Partial | On-device local memory/prefs; purpose/expiry consent model not built. |
| PRO proactive suggestions | Partial | Rule-based alerts only; prediction metrics unrun. |
| FEED activity cards | Implemented (existing UI) | Same layout; read/briefing card mapping added. |
| SYNC push/offline | Partial | Background 15-min sync + notifications; cursor/version conflict engine not built. |
| APR approval integrity | Implemented (existing + policy) | Transactional one-decision dispatch, 409 on stale/expired; multi-phone race test not run. |
| EXEC execution/evidence | Partial | Idempotency keys, receipts and read-back for writes; lost-ack reconciliation needs provider sandbox. |
| MULTI multi-action | Existing cloud plan support | Parent-child outcome matrix unrun. |
| SET settings/usage | Existing settings screen | Usage/billing/support cases unrun. |
| DATA privacy/export/deletion | Partial | Account-scoped storage, redaction helpers; export/deletion jobs unrun. |
| HW physical tests | Blocked | No hardware; cannot be verified in software. |
| OPS reliability release | Partial | Live health marker, worker recovery timer; load/restore drills unrun. |

## 5. Open blockers

- Real 07:30 notification delivery needs one morning observation on the phone.
- Calendar write provider acceptance test needs a dedicated private test calendar
  (create → approve once → independent readback; decline leaves count unchanged).
- Two-phone approval race and lost-ack reconciliation need a test tenant.
- Physical ring capture, radio, battery, thermal and haptic tests need hardware.
- Full 126-case register (Word document) was supplied as text; automated mapping
  to case IDs is not yet wired into CI.

## 6. Feature flags & rollback

Environment variables on the backend (all default on; set `0` to disable):

- `OS_FLAG_CALENDAR_REVIEW` — require approval for calendar writes
- `OS_FLAG_MAIL_REVIEW` — require approval for email/chat sends
- `OS_FLAG_CALENDAR_WRITE` — allow calendar writes at all
- `OS_FLAG_MAIL_SEND` — allow email/chat sends at all

Rollback: previous backend revision `db80484` on `render-deploy`; previous app
APK `0.2.73` (versionCode 79). No database migrations were added by this pass.

## 7. Pass 3 — routines, memory and proactive task alerts (app 0.2.75)

Added without changing any screen or style (CSS hash unchanged):

- **Recurring reminders (routines)** — e.g. "remind me to call Rahul every
  Friday at 5pm", "every weekday at 9:00", "every month on the 5th at 10am".
  Stored per account on-device; when the local day/time arrives the routine
  creates today's task once (deduped per local date) and it flows into tasks,
  briefings, My Day and due reminders. `my routines` lists them; `stop routine
  <name>` removes one. Verified: weekly Friday 17:00 stored as
  `{freq:'weekly',days:[5],clock:'17:00'}` and a daily 12am routine produced a
  task immediately.
- **Personal memory (opt-in)** — "remember my preferred meeting hour is 10am"
  saves a key/value fact with a 180-day expiry; `what do you remember` lists
  saved facts; `forget <key>` deletes matching facts. Verified save → list →
  forget.
- **Proactive alerts expanded** — due-soon / overdue on-device tasks (within
  60 minutes, deduped per task and day) and an air-quality warning when AQI is
  150+ (in addition to rain, heat/cold, event starting soon, important mail).
  Respects quiet hours and never writes to external apps.
- **First-meeting & review workflows** from section 1 deployed live
  (`/health` reports `features: [... "calendar-review"]` and the four flags).
- Updated Android build: **0.2.75 / versionCode 81** (`mobile-app/apk/OpenSlash.apk`).
  On-device install pending phone reconnection; bundle validated in headless
  Chromium (routines/memory script: 0 page errors).

Still not implemented in this pass (unchanged blockers): physical ring tests,
provider sandbox race/lost-ack/booking/payment flows, full sync-cursor engine,
cloud memory/consent API, export/deletion jobs.

## 8. Full verification run (24 Dec 2026, app 0.2.75 / backend e00095d)

All checks below were actually executed; results are recorded as observed.

| Area | Check | Result |
| --- | --- | --- |
| Backend | `tsc --noEmit -p apps/backend/tsconfig.json` | pass (exit 0) |
| Backend | Read digest fixtures (calendar/mail/tasks) | pass |
| Backend | Intent classifier (22 + 26 cases) | pass |
| Backend | Range/query defaults (`list_events` today/tomorrow/week, inbox, tasks) | pass |
| Backend | First-meeting answer + review policy (8 cases) | pass |
| Live API | `/health` features + flags | `ring-read-digest`, `ring-read-guard-2`, `morning-briefings`, `calendar-review`; all four flags true |
| Live API | `/ring/health`, `/`, `/ring` | 200; ring health ok (OpenRouter/Supabase configured) |
| Live API | `/api/ring/notifications` unauthenticated | 401 (auth enforced) |
| Live web | `openslash.vercel.app` / `virtual-ring` | 200 / 308 redirect |
| App bundle | `tsc -p tsconfig.web.json --noEmit` | pass |
| App browser | Intelligence suite (briefing, weather alert, weather/tasks/complete/My Day/summary/plan/approvals/greeting/cloud fallback) | pass, 0 page/console errors |
| App browser | Read card (“Your schedule”, digest, no Meet/time-zone rows) | pass |
| App browser | Cloud-briefing dedupe | 1 briefing card, day marked done |
| App browser | Routines + memory suite | pass (weekly Friday 17:00 stored; daily task created; remember/list/forget) |
| Local web | Website, contact, virtual ring | 0 console errors, 0 failed requests |
| Phone | Last on-device check | 0.2.75 (code 81) installed and launched on 24 Dec; no JS errors in logcat |

Device note: the phone disconnected from adb before this verification run's
notification-screen check, so the latest on-device screenshot check could not be
repeated here. Backend and bundle checks above are current.

Still unverified (need environment): real 07:30/21:00 delivery observation,
live provider calendar write/decline/race/lost-ack on a test calendar, physical
ring hardware, partner sandbox bookings/payments, and the full 126-case mapping.
