# Design: ktlint formatting

Formatting-only pass. `.editorconfig` documents suppressed rules (property-naming and function-naming for intentional names, plus any rule whose fix changes behavior). Run ktlint auto-format, never manual logic edits. Proof of no functional change: for every changed file compare the token stream of the old and new version ignoring whitespace, newlines, import order, trailing commas and added/removed braces around single `when` branches (list any such categories explicitly), and run the full suites. Anything that is not auto-fixable is reported, not hand-fixed.
