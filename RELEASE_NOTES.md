# Studio JMeter Plugin — v1.1.1 Release Notes

**Release Tag:** `v1.1.1` | **JMeter:** 5.6.3 | **Java:** 8+

---

## What's New in v1.1.1

- **Respects `bin/user.properties`**: Removed automatic writes to `bin/user.properties` from `StudioUndoBootstrapCommand`. Undo history defaults to `5` **in memory only** when `undo.history.size` is unset, while respecting any explicit value (including `0`) configured by the user.

## What's New in v1.1.0

- **Large Payload Load UI & Progress Bar**: Fast `PlainView` / `lineWrap` optimization prevents UI freezes on huge payloads (100 MB+ tested), with a non-blocking progress bar and **Cancel** button placed after the `?` toolbar icon.
- **Custom Aggregate Report Columns**: Show, hide, and reorder columns (including **Success Count** and **Fail Count**) per Aggregate Report listener, with **Apply** / **Reset Default** and proper `.jtl` / `.csv` loading.
- **Redesigned Compare JMX (`Ctrl+Alt+D`)**: Side-by-side **Base Script** vs **Compare Script** diffing with Thread Group / Transaction filters, variable-aware diff matching, maximize support, **Merge to Base**, and **Export Changes** (CSV).
- **Action-by-Action Undo & Redo (`Ctrl+Z` / `Ctrl+Y`)**: Works across unsaved and saved `.jmx` plans for both tree edits and Notepad-style text edits.
- **JSON / Regex / Boundary Correlation Fixes**: Reliable JSONPath extraction on complex nested/escaped JSON responses and async search on large responses.
- **Cleanup**: Removed **About Studio plugin** menu item and removed the `$` / `{` / `Ctrl+Space` variable auto-suggestion popup (`AutoComplete`).

---

## What's Included

1. **Beautifier & Linter**: Format, compact, word-wrap, and validate/auto-fix JSON, XML/HTML, SQL, GraphQL, Groovy/JS, YAML, and CSV.
2. **Correlation Value Finder**: Locate dynamic values in View Results Tree responses and auto-match the target sampler.
3. **Parameterization**: Create variables in User Defined Variables, CSV Data Set Config, or `user.properties`.
4. **Sampler Aligner & TX Prefixing**: Align sampler/controller names and prefix Transaction Controller child samplers.
5. **Enhanced `Ctrl+F` Search**: Sampler and transaction name search in JMeter's tree.
6. **Runtime Aggregate Report SLA**: Highlight Aggregate Report metrics against SLA thresholds during/after runs.
7. **Copy & Edit Aggregate Results**: Copy listener tables and edit table contents inline.
8. **Auto Response Extraction**: Create JSONPath, Regex, XPath, and Boundary Extractors from View Results Tree with live validation and Search / Replace.
9. **Variable Selector & Update**: Right-click variable replacement and two-way refactoring.
10. **Variable Inspector (`Ctrl+Alt+I`)**: Auto-detects all variables across 7 tabs with unused-only filtering and CSV export.
11. **Dynamic Pacing (Little's Law)**: Thread Group pacing calculator, applier, and validation runner.
12. **Git & JMX Backup (`Ctrl+Alt+G`)**: JMX-only Git commit/push/pull/branch/restore (encrypted credentials) + offline local `.jmx` snapshots without requiring Git.
13. **Saved-Script Undo & Redo**: 5-step toolbar `↶` / `↷` buttons that restore saved `.jmx` versions and reload the tree.
14. **Compare JMX (`Ctrl+Alt+D`)**: Transaction-aware script comparison, auto-correlate merge, and CSV export.
15. **Visual Mapper (`Ctrl+Alt+M`)**: Test Plan Hierarchy and API Dependency Graph.
16. **Remote System Manager**: Manage remote JMeter servers with Master IP display.
17. **Dark Liquid Glass & Tamil Language**: Opt-in Dark Liquid Glass Look & Feel and Tamil (`தமிழ்`) localization.
