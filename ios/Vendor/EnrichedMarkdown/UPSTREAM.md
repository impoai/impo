# Vendored response renderer

Source: https://github.com/software-mansion-labs/enriched-markdown-ios
Version: 0.3.0
Commit: b5e6da71d9197842b242e4a0096d63d249bf364a
Imported: 2026-10-07
License: MIT; see LICENSE. MD4C keeps its copyright and MIT license in core/md4c.

The Swift renderer, C++ parser shim and MD4C source are compiled from this directory.
No remote Enriched Markdown package or RaTeX binary is used. The local Xcode targets
isolate Swift 5 vendor code and C++17 from the Swift 6 application.

Local adaptations:
- Compile the core and math source together; replace package access with internal.
- Include an offline MathJax/SwiftDraw adapter and MIT SVG geometry helpers from LaTeXSwiftUI.
- Keep normalization, rendering and interactions in this copyable source directory.
- Show whole-message actions first; Select Text enters native range selection.
- Freeze rendered content and copy source together while a native selection is active.
- Add selection-state reporting and edge scrolling in the enclosing conversation.
- Exit abandoned selections on outside taps and fresh body touches; keep handle drags active. Anchor the compact selection menu around selected lines.
- Restore equation source in plain/HTML copy, including equations inside table cells.
- Accept only web/mail/telephone links and HTTP(S) image destinations.
- Preserve paragraph leading while indenting lists, space list items and retain
  continued paragraphs without duplicate markers; restore enclosing block styles.
- Let table rows expand for tall math, and apply heading margins without fake lines.
- Keep Debug-only observation hooks for UI acceptance tests.

Host styling and conversation scroll coordination remain in each app's adapter. Source updates must revalidate native selection, copying, streaming,
Dynamic Type, horizontal tables, math baselines and chat scrolling.

Impo provides Lucide menu artwork through `MarkdownMenuIcons.imageProvider`; standalone
hosts retain the upstream system-symbol fallback. This changes menu images only.
