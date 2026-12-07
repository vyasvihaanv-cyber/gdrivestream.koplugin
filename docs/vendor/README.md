# Vendored browser assets

## `foliate/`

[Foliate JS](https://github.com/johnfactotum/foliate-js) by John Factotum,
licensed under the **MIT License** (see `foliate/LICENSE`). Vendored unmodified
from upstream `main` so the PWA works offline on static hosting.

- `view.js`, `epub.js`, `mobi.js`, `fb2.js`, `comic-book.js`, `pdf.js`,
  `paginator.js`, `fixed-layout.js`, `progress.js`, `epubcfi.js`, `overlayer.js`,
  `text-walker.js`, `search.js`, `tts.js`, and helpers.
- `vendor/zip.js`, `vendor/fflate.js` — upstream zip/deflate shims.
- `vendor/pdfjs/` — PDF.js runtime (`pdf.mjs`, worker, CMaps, standard fonts)
  used by the experimental PDF engine.

Do not hand-edit these files; update by re-copying from the upstream repository.
