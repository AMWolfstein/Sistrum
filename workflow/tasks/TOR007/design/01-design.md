# Design: dead-code, string and dependency cleanup

Source of truth: TOR004 audit-report sections 4.2, 4.5, 4.6, 6 (batch 6). Re-verify zero references before each deletion; a symbol used only by tests stays. Strings: remove from values/strings.xml and all locale files; keep any key used by tests or by a non-Kotlin reference. Font: if Material Symbols constants are removed, regenerate the subset via `subsetMaterialSymbolsFont`. Dependencies: remove only graphics-shapes and icons-lucide-android after confirming no import; keep androidsvg-aar (Markwon runtime SVG).
