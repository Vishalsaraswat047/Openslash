# OpenSlash Ring — Mobile App (concept screens)

Everything needed to show the OpenSlash mobile application concept screens on their own,
outside the website.

## Files

```
mobile-app/
├── index.html                  ← the page with the five phone screens
├── css/app.css                 ← styles for this page only (phone mockups)
├── assets/img/openslash-logo.png + favicon.svg
└── fonts/                      ← Inter (self-hosted)
```

## The five screens

1. **Home** — greeting, ring status, recent activity
2. **Notification centre** — AI approvals and completed actions *(primary screen)*
3. **Task details** — a request in progress with live steps and options
4. **Connected apps** — planned integrations and permissions
5. **Ring management** — battery, direct cloud link, haptics, software

## View it

No build step and no server needed — just open `index.html` in a browser. Screens are pure
HTML/CSS, sized in container units, so they scale cleanly at every screen size (on narrow
screens the row becomes a horizontal swipe carousel).

The app is a concept interface and is in development — these screens illustrate the planned
experience.
