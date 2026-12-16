# Remaster baseline (il-011, part A)

What Input Layer does at commit `4156e19` (build 89), area by area, and what
shows each thing still works. The remaster (il-011) may change none of it
without saying so in a build's notes. "Builds" point to the rows of
ROADMAP.md → Done, which hold the full wording; this list does not replace
them.

Measured on the VM, 2026-12-16: `./gradlew test` passes, 156 tests in 32
classes, 0 failures, the same for the debug and the release variant. (This
line first said 235: the VM's release variant had stale results, 79 tests
from an older build, and they were added in. Rebuilt with
`--rerun-tasks`, both variants run the same tests.)

**Shown by** has three values:
- a test class: the behaviour is checked without a phone;
- *part*: tests cover the logic, the touch or the screen needs the phone;
- *device*: nothing checks it but a person. These are the lines a new core
  can break unnoticed, so part B starts by giving them touch-replay tests.

## 1 · Typing (upstream's core today)

| What | Builds | Shown by |
|---|---|---|
| Tap, 8 swipe directions, hold, slide, circle and round-trip gestures on a key | upstream | `TouchReplayTest` · part (which key is under the finger: device) |
| Modifiers: Shift (double-tap locks, ↑ Caps Lock, → Compose), Ctrl, Alt, Fn, latched and locked | upstream, 36 | `KeyModifierTest`, `ModmapTest`, `ComposeKeyTest`, `TouchReplayTest` (latch, lock, hold, auto-capitalisation's shift) · part |
| Key values: characters, key events, strings, macros, old syntax | upstream | `KeyValueParserTest`, `KeyValueTest` |
| Auto-capitalisation, numeric and PIN layouts for number fields, password fields | upstream | device |
| Landscape and split (foldable) layouts | upstream | `LayoutLandscapeModifierTest` · part |
| Emoji pane, voice typing switch, vibration, key repeat | upstream, 69 | key repeat: `TouchReplayTest`; the rest: device |
| Backspace: ↑ switches ⌫ / ⌦, ↓ cuts the selection, ← applies Verse's look, split ⅔ ⌫ / ⅓ ⌦ when 2 keys wide | 17, 38, 48–49, 70, 72 | `KeyMapTest.backspace_split` · part |
| Ctrl ↖ undo, Ctrl ↗ redo | 39 | device |
| Hold a key opens its editor when key repeat is off | 69 | `TouchReplayTest` · part (the editor opening: device) |

## 2 · Layouts

| What | Builds | Shown by |
|---|---|---|
| Input Layer AZERTY, QWERTY, QWERTZ with the two symbols pages; "System" picks by language | 57–58 | `OwnLayoutTest` |
| Input Layer's bottom row on every layout; ?123 and Shift traded, Ctrl on ?123 ↓, ?123 wider | 61, 67–68 | `KeyMapTest` (`symbols_and_shift_swap`, `symbols_wider_backspace_tighter`) |
| Upstream's layouts as *Legacy · …*, custom XML layouts | 57, 61 | `check_layout.py` (build step) · part |
| Studio → Languages: ticked layouts, switched from the quick language | 61, 71 | device |
| Key arrangement: change a tap or swipe, text on a key, swap, width, split / join, as an overlay applied last | 65–68 | `KeyMapTest` |
| Saved arrangements ("Layout N"), picked again | 71 | `SavedLayoutsTest` |
| Layout editor, `layout` modules, `layout:<name>` keys with page behaviours | il-006 | `LayoutDocTest` · part |
| Key picker: every key of every layout, Music, Emoji, search | 65–66 | `KeyCatalogTest` |
| Code table: every Unicode block, search by character, code or name, grid like the code charts | il-009 (87–88) | `CodeTableTest` · part |
| Quick names for every action, either name accepted, old names still import | il-008, 80–81 | `QuickNamesTest`, `RenamesTest` |
| Behaviours per key (toggle / once / word / timed), found with a search | il-005 | `BehavioursTest` · part |
| `app:<package>` keys open an app | il-004 | `AppKeyTest`, `AppPickTest` · part (il-004 still open: keyboard up in the opened app) |

## 3 · Quicksbar and quickedit

| What | Builds | Shown by |
|---|---|---|
| Quicksbar: quicks with a tap and up to 8 swipes, drawn like keys, a shade brighter | 2–3, 9 | `QuickTest`, `StudioConfigTest` |
| Order: quickequip · quick suggestions · quick cursor · quick language · quickedit | 71, 73 | `StudioConfigTest.container_order`, `quicksbar_keys` · part |
| Quick language: next / previous / list, ↓ saves the arrangement, → picks one; `⬇ EN` when a dictionary is missing | 4, 10, 61, 71 | device |
| Quickequip: edit mode, copy, key repeat on/off, backspace split on/off | 65, 69, 71 | device |
| Quickedit: layers of focus (whole, bars, rows, keys), tap an element to select, ↑ ↓ size, move | 9, 26–27, 74 | `ArrangeTest`, `HeightsTest` · part |
| Heights: clamped, repaired on start, Back undoes one step, long Back all | 62 | `HeightsTest` |
| `changeheight` modules | 2 | `StudioConfigTest.heights` |

## 4 · Edit strip

| What | Builds | Shown by |
|---|---|---|
| Scope (Word … All, custom), nests on every strip tool: tap cycles, swipes switch and list | 14–16, 19–21 | `EditToolsTest` |
| Sector: step, add, remove, move; excl / incl / desel; direction arrow; the arrow next to space | 18, 22–24, 29, 35–37 | `EditToolsTest.inclusive_exclusive`, `words` · part |
| View (formats, syntax remembered per app) and Verse (Case, Serif, Sans, Type, Shapes, Marks, Fonts, plain) | 19–20, 23, 42 | `EditToolsTest` (`formats`, `syntax_by_app`, `unicode_styles`, `verse_nests`, `cases`) |
| Apply: Backspace ← the look, Shift ← the format | 48–49 | part (`EditToolsTest`), touch: device |
| Typing in format: Scope ↓ starts, Scope ↑ pushes, on a range, shown in the selection bar | 21–22, 24, 28–30, 32–34 | device |
| Spec (a lens of selection steps) and Vert (one faithful operation), saved and replayed | 31–32, 43 | `OpsTest`, `VertRunTest` |
| Space: ↓ resets nests, ← saves a nest config, ↑ next config | 21 | device |
| Corruptions as Verse looks (`corruption` modules) | il-010 (89) | `CorruptionTest` · part |

## 5 · Clipboard and Memory

| What | Builds | Shown by |
|---|---|---|
| Pane in the suggestion bar's place, corner icons open, switch and close it | 10–11, 44–47 | device |
| Clipboard: history 30%, pins, filter by type, top bar with the last three copies | 11, 50 | device |
| Memory keeps every copy under its content type; nothing from password fields or sensitive copies | 12, 41, 51 | `ContentTypeTest`, `ClipKeeperTest`, `MemoryStoreTest` |
| Memory: three columns, categories, groups of alike items, history per restart | 13, 51–52 | `MemoryStoreTest`, `ContentTypeTest.alike_items_are_grouped` · part |
| Editing an item with the keyboard and the edit strip | 44, 52 | device |
| A failure in Memory shows as a message, never stops the keyboard or Studio | 54–55 | `ContentTypeTest.patterns_are_icu_safe`, `MemoryStoreTest.unreadable_file_kept_aside` |

## 6 · Suggestions

| What | Builds | Shown by |
|---|---|---|
| Suggestion bar 28dp, suggestions only | 6–7, 10 | device |
| Learns from typing: own words first, new words after two uses, next words | 40 | `UserWordsTest` |
| Quick suggestions switches the suggestions' language | 4, 71 | device |

## 7 · Studio, modules, updates

| What | Builds | Shown by |
|---|---|---|
| The app's icon opens Studio; Legacy settings holds upstream's settings | 53, 56 | device |
| Modules: data only, import, export, use, delete; refused when malformed or too large | 1 | `ModuleTest`, `ModuleStoreTest` |
| Updater: all releases sorted by build number, beta and stable, past builds restored | 1, 5, 25, 60, 63–64 | `UpdaterTest` · part |
| Crash reports kept on the phone, never typed text | 59 | device |

## What the list says about the core

Counted in `srcs/juloo.keyboard2` at `4156e19`: 28 000 lines, of which
15 000 in `studio/` (40 files). The seam between the two is narrow on
Input Layer's side and wide on upstream's:

- `studio/` uses `KeyValue` (9 files), `KeyboardData` (4), `Config` (4),
  `Theme` (2), `Keyboard2` and `Keyboard2View` (1 each); it never touches
  `Pointers`, `KeyEventHandler`, `KeyModifier` or `LayoutModifier`.
- Upstream's files call into `studio/` from `Keyboard2` (92 places),
  `KeyValue` (18), `LayoutModifier` (18), `Suggestions` (9), `Config` (8).

So part B has a natural order: (1) Input Layer's own key value and layout
model, with a converter from upstream's, since 13 studio files already
depend on only those two; (2) touch and gestures, the area with the fewest
tests (section 1 is almost all *device*), behind touch-replay tests written
against the old core first; (3) the service (`Keyboard2`), where the 92
calls show Input Layer's features hooked into upstream's flow one by one.

## Touch replay (part B, first step)

`TouchReplayTest` plays scripted touches through the touch handling
(`Pointers`, `Gesture`, `KeyModifier`) on `il_qwerty.xml` and writes down
every report: key down, key up with its modifiers, repeat, slider steps,
latch / lock changes, the hold that opens the key editor. Build 89's answers
are `test/juloo.keyboard2/touch_replay.txt` (39 scripts, 1 500 lines); a new
core must give the same lines. For that, `Pointers` reads its settings and
its timers through `Pointers.Settings` and `Pointers.Timers` (build 90: no
change in what it does).

Not in the replay: which key lies under a finger and the drawing (the
view), and what a reported key then does in the app (`KeyEventHandler`).

Read in the record, kept as they are, since the remaster changes nothing
unsaid:
- A circle that turns back still types the circle's key (capital E on e):
  the gesture is cancelled but the pointer keeps the value.
- Out and back to the middle on a corner with nothing (s, top-right)
  reports a key up with no key.
- Out and back on e's 3 gives F3; on .'s ? gives ¿.
