# Icons

Material Design icons vendored from
[google/material-design-icons](https://github.com/google/material-design-icons)
(Apache License 2.0), at `24px` / `materialicons` / baseline style.

They are rendered on-device by KOReader's `ImageWidget` (NanoSVG/MuPDF) via
`gds_icons.lua`. Do not hand-edit the SVGs; re-download from the upstream repo
and keep the black fill so they render correctly on grayscale e-ink.

| File | Used by |
|---|---|
| `headphones.svg` | sleep screen title |
| `schedule.svg` | sleep screen clock |
| `battery_full.svg` | sleep screen battery |
| `lock.svg` | sleep screen hint |
| `filter_1..4.svg` | sleep screen corner unlock buttons |
| `play_arrow.svg`, `pause.svg`, `fast_forward.svg`, `fast_rewind.svg` | player controls (available) |
| `graphic_eq.svg`, `menu_book.svg`, `folder.svg`, `cloud.svg` | library/status (available) |

`gds_icons.lua` always falls back to text if an icon or the SVG renderer is
unavailable, so adding an icon is never required for correctness.

## License

Material Design Icons are licensed under the Apache License, Version 2.0:
<https://www.apache.org/licenses/LICENSE-2.0>
