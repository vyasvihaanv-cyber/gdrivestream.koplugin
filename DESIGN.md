# GDriveStream — UI Design Guidelines

Single source of truth for all three surfaces. Derived from **Material Design 3**
(m3.material.io) and the **Checklist Design** foundations/components checklists
(checklist.design). When in doubt, prefer a token from this file over a one-off value.

---

## 1. Principles

1. **One job per screen.** The player plays, the library browses, settings configures.
2. **Always answer back.** Every tap produces immediate feedback: pressed state,
   inline validation, toast, or a loading state. Never a silent no-op.
3. **Design every state, not just the happy path.** Default · hover · focus ·
   pressed · disabled · loading · empty · error · offline.
4. **Progressive disclosure.** Show the common path; tuck advanced options behind
   an explicit "Advanced" disclosure that stays open while editing.
5. **Accessible by default.** 44 px minimum touch targets, visible focus rings,
   labels for icon-only controls, live regions for async status, 4.5:1 text
   contrast, respect `prefers-reduced-motion`.

---

## 2. Design tokens

Tokens are the same *names* on every surface, mapped to each platform's idiom.
Numeric values are the single source of truth; platform themes must not invent
new values inline.

### 2.1 Spacing (4 dp grid)

| Token | Value |
|---|---|
| `space-1` | 4 |
| `space-2` | 8 |
| `space-3` | 12 |
| `space-4` | 16 |
| `space-5` | 24 |
| `space-6` | 32 |
| `space-7` | 48 |

No arbitrary margins. Screen edge = `space-4`; card padding = `space-4`;
gaps between cards = `space-3`.

### 2.2 Shape

| Token | Value | Use |
|---|---|---|
| `radius-sm` | 8 | chips, small buttons |
| `radius-md` | 12 | inputs, list rows |
| `radius-lg` | 16 | cards |
| `radius-full` | 999 | pills, badges, FAB |

### 2.3 Typography scale

| Token | Size / line-height / weight | Use |
|---|---|---|
| `type-display` | 28 / 36 / 700 | hero / now-playing title |
| `type-headline` | 22 / 28 / 700 | screen titles, `h3` |
| `type-title` | 17 / 24 / 600 | card titles, list rows |
| `type-body` | 15 / 22 / 400 | body copy |
| `type-label` | 13 / 18 / 600 | buttons, labels, captions |
| `type-caption` | 12 / 16 / 500 | metadata, timestamps |

Body copy never below 13 px on the PWA/Android; never below KOReader's
`smallinfofont` on e-ink.

### 2.4 Color roles (M3 semantics)

| Role | Dark value | Notes |
|---|---|---|
| `primary` | `#5B8CFF` | primary actions, active state |
| `on-primary` | `#FFFFFF` | |
| `primary-container` | `#1B2A4A` | selected/tonal surfaces |
| `surface` | `#0F1116` | app background |
| `surface-container` | `#181C24` | cards |
| `surface-container-high` | `#212632` | raised elements, inputs |
| `outline` | `#2B3242` | borders |
| `on-surface` | `#F3F4F6` | primary text |
| `on-surface-variant` | `#9AA3B2` | secondary text |
| `success` / `error` / `warning` | `#22C55E` / `#EF4444` / `#F59E0B` | status only |

Color is never the *only* signal — always pair with an icon or text.

### 2.5 Motion

| Token | Value |
|---|---|
| `motion-fast` | 120 ms ease-out |
| `motion-base` | 200 ms ease-out |

All transitions are opt-in and disabled under `prefers-reduced-motion: reduce`.

### 2.6 Touch targets & focus

- Minimum interactive size: **44 × 44** (PWA) / **48 dp** (Android).
- Visible `:focus-visible` ring: 2 px `primary`, 2 px offset.
- Icon-only controls require `aria-label` / `contentDescription`.

---

## 3. Per-surface mapping

### 3.1 PWA (`docs/index.html`, `phone_player.html`)

- Implementation: CSS custom properties in `:root` (tokens above) + existing
  component classes. Minimize inline `style="…"`; move to classes.
- Nav: real `<button>`s, inline Material icons, `aria-current="page"` on active.
- Status: `#msg_box` is `role="status" aria-live="polite"`.
- Use `esc()` for **all** interpolated text; never build `onclick` from unescaped data.

### 3.1a Desktop web reader (inside PWA)

- Implemented as a full-screen `#view_reader` overlay, not a separate app.
- Uses the vendored [Foliate JS](https://github.com/johnfactotum/foliate-js)
  engine (`docs/vendor/foliate`, MIT) for EPUB/PDF/MOBI/KF8/FB2/CBZ.
- Custom engines handle TXT/Markdown/HTML; HTML is sanitised (scripts,
  iframes, forms and `on*` handlers removed) before rendering.
- Reader chrome uses the same tokens through `--rd-*` aliases, with three
  reading themes. Reading prefs persist in `localStorage`; position syncs via
  `gdrivestream_progress_<fileId>.json` with `reader: "web"` + `reader_fraction`.

### 3.2 Android (`android/…/ui`)

- Implementation: `MaterialTheme` with `GdsColors`, plus `Typography`,
  `Shapes`, light/dark schemes, and dynamic color when available.
- Specs must consume `MaterialTheme.colorScheme.*` / `typography.*`; no raw hex
  in screens (existing `GdsColors` usages are the documented exception).
- Prefer `FilterChip` / `SegmentedButton` over ad-hoc buttons; `Snackbar` for
  transient status (M3), not custom banners.

### 3.3 KOReader plugin (e-ink)

- Grayscale only, no animation, no color-coded status. Hierarchy comes from
  **size, weight, spacing, and rules**.
- Minimum tap target ≈ `Screen:scaleBySize(44)`.
- Icons: Material Design icons (Apache 2.0) vendored under
  `gdrivestream.koplugin/icons/`, rendered with `ImageWidget` (NanoSVG/MuPDF)
  at a fixed square size; every icon has a text fallback if loading fails.
- Layout: one column, centered, generous whitespace; no more than 3 type sizes
  per dialog.

---

## 4. Checklist (self-audit)

Legend: ✅ done · ◐ partial · ☐ todo

| Area | Item | PWA | Android | KOReader |
|---|---|:--:|:--:|:--:|
| Tokens | Spacing scale applied (no magic numbers) | ✅ | ◐ | ☐ |
| Tokens | Typography scale applied | ✅ | ✅ | ◐ |
| Tokens | Color roles / grayscale ramp defined | ✅ | ✅ | ◐ |
| Button | Default/hover/focus/pressed/disabled/loading | ✅ | ◐ | ◐ |
| Button | ≥ 44 px touch target | ✅ | ◐ | ☐ |
| Icon | Semantic icons, labelled icon-only buttons | ✅ | ◐ | ◐ |
| Input | Visible label, inline error, focus ring | ✅ | ◐ | ◐ |
| Toast | Announced (`aria-live`), auto-dismiss, dismissible | ✅ | ◐ | ◐ |
| Loading | Skeleton/spinner for > 300 ms work | ✅ | ◐ | ◐ |
| Empty | Helpful empty state with next action | ✅ | ◐ | ◐ |
| Error | Actionable message + recovery path | ✅ | ◐ | ◐ |
| A11y | Focus visible, logical order, labels | ◐ | ◐ | n/a |
| A11y | Contrast ≥ 4.5:1 | ✅ | ◐ | ✅ |
| Nav | Persistent location, active state | ✅ | ◐ | n/a |
| Motion | `prefers-reduced-motion` respected | ✅ | ◐ | n/a |
| Responsive | No horizontal scroll at 320 px | ✅ | ☐ | n/a |

### Applied so far

- **PWA**: tokenised `:root` (M3 colour roles, 4-px spacing, type scale,
  radius, motion); larger touch targets; `:focus-visible` rings; hover/pressed/
  disabled states; spinner + loading state for folder loads; actionable empty
  and error states with Retry; `role="status" aria-live="polite"` toast;
  icon nav with `aria-current`; accessible list rows (role/tabindex/keyboard);
  app icons + manifest `id`/`scope`/icons; reduced-motion support.
  Desktop **reader** (`view_reader`): full-screen overlay with Foliate-backed
  EPUB/PDF/MOBI/AZW3/FB2/CBZ, custom TXT/Markdown/sanitised-HTML engines, TOC
  drawer, paginated/scrolled flow, dark/light/sepia themes, text-size and
  line-spacing controls, keyboard navigation, download progress, retryable
  errors, and reading-position sync through the same `gdrivestream_progress_*`
  app-data snapshots used by the Kindle.
- **Android**: Material 3 `Typography` + `Shapes` + light/dark `ColorScheme`
  in `Theme.kt`; fixed the Settings "Advanced" panel collapsing mid-typing.
- **KOReader**: `gds_icons.lua` icon system (Material SVG, text fallback) and
  sleep-screen restyle — numbered corner icons, headphone title icon,
  clock/battery icons, lock hint icon. Now Playing buttons use the same
  vendored Material icons (icon + label, text fallback, white play/pause
  glyphs on the inverted button), and the audio sleep screen now shows
  KOReader's default wallpaper (screensaver image, falling back to the
  bundled `resources/koreader.png`) behind the unchanged unlock/status
  features, with the status text in a white message box. Web-reader progress is applied on open
  via `GotoPercent`, while crengine xpointers stay authoritative for Kindle reads.

### Still to do

- Android: replace ad-hoc banners with M3 `Snackbar`, audit touch targets and
  content descriptions, consolidate remaining raw colours onto `MaterialTheme`.
- KOReader: apply the icon/token system to the browser menu and
  settings dialogs (Now Playing buttons and both sleep screens are done);
  define a grayscale type ramp module shared by all screens.
- PWA: replace `<div onclick>` rows in the remaining lists (tracks, chapters,
  bookmarks) with the same accessible pattern; add inline validation.

Update this table as items are completed. New UI work must not regress a ✅.
