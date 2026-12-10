# Swan Input Method

[简体中文](./README.md)

Swan Input Method is a deeply customized Android IME based on [Fcitx5 for Android](https://github.com/fcitx5-android/fcitx5-android).  
The current app name is `天鹅输入法`, and the main package name is `org.fxboomk.fcitx5.android`.

This fork mainly strengthens two areas:

- Clipboard workflow: it turns local clipboard, cross-device clipboard, and image/file clipboard handling into a more complete workflow.
- Prediction and extensibility: it keeps the Fcitx5 multi-engine architecture while further improving extensible scenarios such as the RIME plugin.

## Recent Updates

This update covers 46 non-merge commits from December 2 through December 10, 2026.

- **Shuangpin schemes and English candidates**

  - The custom Shuangpin syllable mapping page can import scheme files and apply the editable built-in Shoudao preset. Long-press popups on 18-key group keys preserve symbols for every letter in the group.
  - Restored common English candidates such as `map`, `like`, and `well`. For ordinary mixed input, both the 18-key and 26-key layouts show up to one English candidate on the first page of the horizontal bar and floating menu. English selections influence future ranking, and spelling correction limits letter substitutions to adjacent keys.
  - Uncommon English completions remain selectable on later pages. Higher-ranked learned Chinese candidates can fill the first page and move English candidates to a later page.
  - First-page English completions can be up to twice the input code length. Automatic Chinese and English completions have separate limits across all pages, defaulting to seven and three respectively. Explicit English prefix searches such as `get*` and `beaut*` are independent of those limits.

- **Candidate display and responsiveness**

  - Shuangpin correction placement accounts for input length and the number of candidates that actually fit. The default hint can take the second slot when at least four candidates fit. The horizontal bar uses less space below the text and bolds the highlighted candidate.
  - LibIME avoids repeated traversal and scoring during decoding. English lookup uses the first letter and word length to narrow the search, and reads learned frequencies by prefix. The candidate bar reuses width measurements, and text-only lists skip symbol layout calculations.

- **Rime and input method switching**

  - Manage Rime Data Directories lets you create, rename, and switch between independent directories or delete an inactive custom directory. After importing a ZIP, you can switch to the imported directory and deploy it immediately.
  - The language-key picker groups built-in and custom Shuangpin schemes. The Rime section shows enabled schemas and marks the active one.

- **Clipboard**

  - Long-press an entry and choose Extract to see results grouped by type. Tap any result to insert it, or copy all results together. The Keywords tab follows Images & Files, and search status has its own space above the results.

- **Symbols and emoji**

  - The symbol panel defaults to a bottom category bar and also offers a left sidebar. Long-press popup gestures work in the symbol panel, and the symbol, emoji, and kaomoji panels all return to the letter keyboard.
  - General flag searches use the app language and recent selections to prioritize results. The bundled Pinyin emoji dictionary has more entries, and expanded emoji groups follow the order of their source words on the first page.

- **Settings, updates, and compatibility**

  - Settings dialogs show descriptions in the app language, and the language settings icon follows the theme. Fixed Chinese translations for OpenCC profile names, the navigation-bar button that hides the keyboard, and window configuration handling before IME initialization.
  - App and plugin updates use the same localized "Already on the latest version" message. Plugin version checks recognize ABI suffixes in APK filenames, and downloads can reuse cached APKs that match the release asset's name and size.

## Highlights

### 1. Stronger clipboard workflow

- Clipboard categories in the main app:
  - Local
  - Other Devices
  - Images & Files
  - All
- Image entries can show thumbnails.
- URL entries support an `Open link` context action.
- Image entries support a `View image` context action via the system default app.
- Image and file clipboard items are preserved as URI-based entries whenever possible, so file sending works beyond plain text.
- Long-text clipboard entries (more than 10 characters) support tokenized/chunked presentation for easier browsing and reuse.
- Clipboard text is automatically classified into URLs, email addresses, phone numbers, IP addresses, and numbers in a separate searchable "Keywords" category, which can also be cleared independently.
- Long-press a clipboard entry and choose "Extract" to browse results by type, insert a single result, or copy them all.
- In browser address fields, a recently copied URL can appear briefly as a candidate and be committed with one tap.
- Clipboard history limits can be configured per category.
- Clipboard category switching and search refresh are more stable, reducing stale results when changing categories or reopening the search overlay.

### 2. Clipboard sync plugin

The project already integrates the `clipboard-sync` plugin build chain and can build/install it together with the main app.

Currently supported clipboard sync backends:

- [`OneClip`](https://oneclip.cloud/)
- `ClipCascade`
- [`SyncClipboard`](https://github.com/Jeric-X/SyncClipboard)

Plugin capabilities include:

- Automatically pulling desktop clipboard records to Android.
- Supporting multiple clipboard content types including text, images, and files.
- Pushing Android clipboard content back to the server.
- Manually uploading clipboard entries to the server when on-demand sync is needed.
- Background keep-alive, reconnect logic, foreground service mode, and quick settings tile control.
- OneClip pull, push, image, and file downloads support access tokens.
- File sync can save to the configured directory while preserving Unicode characters such as Chinese text in filenames where possible.
- Sync filters for:
  - text length
  - file extensions
  - maximum file size
- Built-in settings for connection testing, push testing, and system clipboard permission guidance.
- Disabling sync no longer starts the foreground service by mistake; network callbacks and Android foreground-service API checks are safer, and settings, plural resources, permissions, and directory selection follow the host app language.

If your workflow is “copy on desktop, input on phone” or “copy on phone, receive on desktop”, this fork treats it as a core feature.

### 3. Prediction and input-method extensibility

- Keeps the original Fcitx5 multi-language input framework.
- Built-in Chinese input supports Pinyin, Shuangpin, and Wubi; Wubi is the only bundled table-based input method.
- Wubi has its own settings page with grouped options for commit behavior, candidate sorting, phrase learning, code hints, and keys/symbols.
- Editable custom Shuangpin schemes support independent mapping editing, explicit syllable overrides, renaming, and separate input-method settings and layouts per scheme; "Zhongwenzhixing" is no longer listed and legacy configs migrate to Ziranma.
- The custom Shuangpin syllable mapping page imports scheme files in `sp.dat` format and can apply the editable Shoudao preset. [Example Shoudao scheme](./samples/user-config/shuangpin/shoudao.ini)
- Shuangpin offers up to three adjacent-key corrections ranked by decoding score and input length. The default hint can take the second slot when at least four candidates fit in the horizontal bar. Selections influence future ranking. Learning is isolated by scheme and raw code, persists across engine restarts, and supports a two-stage manual reset.
- The horizontal candidate bar preserves the best abbreviated-input candidate: it keeps its original rank when naturally visible, or appears at the end of the first page otherwise, alongside any correction recovery hint. Essential candidates have width limits at large font sizes, and digit selection still follows visible order.
- Ordinary abbreviation candidates continue filling the remaining first-page width instead of being displaced by deferred corrections, while expanded lists for custom Shuangpin schemes keep contiguous native indexes.
- Shuangpin abbreviation matching supports a length threshold and a separate fuzzy-initial matching switch; the switch is disabled in the settings UI for 18 keys, retaining its value for use after switching back to 26 keys.
- Both 26-key and 18-key compact Shuangpin layouts support confirming syllables in order from the preedit syllable strip, with an expandable panel from the third syllable and caret-following horizontal scrolling for long codes.
- Pinyin candidates support four pronunciation annotation modes, defaulting to rare characters only; related emoji/symbols can be folded and expanded for selection.
- Pinyin annotations can appear above or beside candidates, with adaptive text sizing for the main candidate and annotation; candidate and annotation fonts can be configured separately, and toolbar height can adapt per input method or submode.
- The 18-key and 26-key Shuangpin layouts share the first-page rules. For ordinary mixed Chinese and English input, the horizontal candidate bar and floating candidate menu can show zero or one English candidate on the first page. Learned Chinese candidates can rank ahead of English and move it to a later page.
- English selections influence future ranking, and spell correction limits letter substitutions to adjacent keys. Chinese and English automatic completions have separate limits across all pages, defaulting to seven and three respectively. Explicit `*` prefix searches are independent of those limits. [18-key Shuangpin guide (Chinese)](./SHUANGPIN_18_KEYS.md#英文候选与长词提示)
- Choose "Candidate details" from a candidate's long-press menu to view a character card with word and character readings, radicals/stroke counts, decomposition, component readings, stroke order, and Unicode information where bundled data is available. Wubi input also shows word and per-character codes, and the complete details can be copied or committed.
- Digit swipes, long presses, and direct text commits select candidates in visible order, folded emoji do not consume an index, and first-page fallback candidates are selectable; the Forget action uses first-page context to adjust correction placement.
- RIME plugin support remains available for custom schemas, dictionaries, and advanced configuration.
- In Rime settings, Manage Rime Data Directories lets you create and switch between independent directories, import ZIP files, and choose to deploy the imported data immediately.
- Prediction, suggestion, and language-model related capabilities from libime and the Chinese plugin stack are preserved.
- The built-in zh_CN KenLM has been upgraded from 4-bit to 8-bit quantization, reducing quantization error and prediction-table entry loss; `scripts/libime-lm` provides reproducible model build and verification scripts.
- The keyboard pulls up ready to type: the fcitx engine stays warm, so returning to the IME or leaving the settings screen no longer repeats Rime initialization and data sync.
- The input hot path has been through several performance passes: fewer Binder round trips per keystroke, fewer redundant candidate renders, and a raised fcitx thread priority.
- [`librime` (the Rime plugin)](https://github.com/boomker/librime) prediction capability has been enhanced so it can learn from user input history and supports backup of prediction data.
- AI prediction and Q&A capabilities have been added and expanded, supporting multiple model providers with dedicated handling for streaming responses, failure fallback, and request throttling. Streaming responses preserve whitespace between words so English translations are no longer glued together.
- The AI provider list now includes options such as Moonshot.
- Model thinking effort can be configured (Off, Low, Medium, High, and Max), and "Model name and effort" shows the model, effort, and availability as a three-line summary.
- The floating panel and expanded candidate area support persona switching, with built-in or custom personas that regenerate content immediately.
- Long-form mode is now Polish: rewrite the text before the cursor according to the active persona, and tap the result to replace the original text.
- Committing a Q&A result from the expanded candidate area inserts a newline before the answer.
- AI candidates support two display modes, Standalone floating window and Expanded candidate area, for browsing more prediction results.
- The floating candidate window supports smart positioning and flipping above the cursor; the physical keyboard can select visible AI/calculator candidates with digits, commit the currently visible candidate or first prediction with Space, and route shortcuts to the arrow-highlighted item.
- Calculator results appear in both the horizontal candidate bar and the floating candidate window.
- The calculator supports factorial, powers, square roots, and `>`, `<`, `>=`, and `<=` comparisons, exposing results as candidate suggestions.
- The number keypad has a scrollable operator column and a two-column landscape layout. Long-press the percent key to enter a per-mille symbol.
- On the virtual keyboard, AI predictions and native/Rime candidates follow the same prediction-space behavior; on a physical keyboard, Space prioritizes the currently visible candidate or first prediction.
- Swiping a digit-key alternate character selects the matching candidate when candidates are visible and still commits the digit otherwise; on a physical keyboard, Rime candidates can be navigated with the arrow keys.
- Horizontal candidate bars support independent item-spacing and highlight styling, with correct refreshes when paging.
- The manually selected keyboard layout is preserved after an input-method restart, reducing unexpected fallback to the default layout.
- Candidate interaction is enhanced: swipe up to pick a character, swipe down to reset frequency, and use an explicit cancel area outside the candidate region; the expanded candidate window uses a more compact adaptive grid. Long-pressing a candidate commits its first or last character; decompose and reset-frequency now require a long press before dragging up/down, which avoids accidental triggers and frees plain up/down drags for scrolling the expanded candidate window.
- The keyboard layer keeps gaining configurable features: MacroKey (including physical-direction up/down swipe macros), a customizable uppercase-key toggle whose lock state survives keyboard rebuilds and layout switches, Shift behavior switches, and popup gesture candidate selection.

### 4. Keyboard layout and popup preset sharing

- A standalone "Keyboard layout management" page centralizes all layouts (set-as-default, move-up ordering, collapse, CRUD, and QR import/share), while the layout editor focuses on content editing with a live preview and is reachable via deep links from the manager; ordering and collapse state are persisted.
- Shuangpin schemes are managed as children of a "Shuangpin" parent layout, with parent-node collapsing, child inheritance, and copy-on-first-edit; the active layout chain shows "profile - Shuangpin - scheme".
- The 18-key Shuangpin layout supports custom editing, live preview, and free letter-group regrouping, with uppercase hints, sublabels, and up/down swipe actions per group key; custom schemes show `l;` only when their mapping uses a semicolon, and group presets plus swipe symbols use a grid picker dialog.
- Swipe an 18-key two-letter key left or right to enter the corresponding letter, or long-press it to choose symbols for either letter.
- Lowercase letters from an 18-key long-press popup use literal input in an editable preedit buffer, committed with Return or punctuation; the syllable strip stays hidden during literal input. See the [18-key Shuangpin guide (Chinese)](./SHUANGPIN_18_KEYS.md) for layout and input details.
- Text keyboard layouts and popup presets can be shared via QR codes.
- Shared data can be imported either by camera scanning or from a file.
- QR images can be previewed before sharing so you can verify the content first.
- Text keyboard layout JSON also supports direct key color configuration, making it easier to share complete visual layout presets.
- Text keyboard layout JSON supports separate portrait and landscape keyboard-height settings for each layout.
- Rime input schemes (submodes) can set their own keyboard height, applied immediately when switching schemes and reflected in the layout preview.
- Keyboard height supports three-level overrides that cascade in order: profile < base layout < submode.
- Opening the layout editor no longer switches the input method you are actually using (it reads the deployed Rime schema_list instead), and previewing a Rime layout uses the Rime engine's own identity, space-key label, and icon, with the preview background matching exactly one keyboard height.
- The keyboard layout editor can move a complete row upward, and alternate characters for custom keys preserve their original text.
- The layout manager shows the active “profile - input method - Rime schema” chain and can hide base layouts that have not been customized; groups with customized child layouts remain visible.
- MacroKey supports macros by physical swipe direction (up/down) and can further configure actions per input state; timings are managed as cards, resolved by the most specific state before falling back to "has code (all)" and "All", and an explicitly empty action blocks fallback. The key editor still migrates legacy configuration automatically.
- A new "Symbol swipe mapping" can configure output for half-width symbols, their Chinese full-width forms, and Caps uppercase forms separately; when Caps is on, key faces show the uppercase swipe symbols as well.
- Symbol-key labels are normalized to ASCII equivalents before reaching the engine, and committing a non-ASCII custom symbol label tops up the candidate first.
- New "Auto-close paired symbols" and "Insert space between Chinese and English" toggles were added; paired symbols support caret placement and paired backspace, hardware backspace also triggers paired deletion, and the spacing option covers preedits committed with Return.
- Punctuation swipe behavior can be configured independently; key widths support per-key overrides with legacy weight conversion, making non-uniform custom layouts easier to build.
- The layout editor marks real alt/alt1 changes as customized, making default and custom key positions easier to distinguish.
- Toolbar and keyboard buttons can be configured to toggle the number keyboard.
- Custom keyboard keys can show configurable uppercase hints, and modified keys are marked with a distinct editor border.
- Popup preset editing can restore default candidate content and continues to support QR import/export.
- Layout list management is separated from editing actions: the manager focuses on ordering, collapsing, adding/removing, and deep links, and custom layouts plus macro popup presets refresh promptly.
- Layout profiles support JSON / ZIP import and multi-profile export: import from a QR code, QR image, JSON file, or ZIP archive (a ZIP can carry several profiles at once), and export by selecting multiple profiles in QR, JSON, or ZIP format.

### 5. Toolbar and UI customization

- Toolbar buttons support both icon-font and drawable-based icon sources, making style unification easier.
- Toolbar button icons can be customized with iconfont code points for a consistent icon-font style.
- Toolbar previews support custom button icons and inline font sizes, with icons tinted according to the active theme.
- Toolbar height can be configured independently, and the candidate bar wraps dynamically within the available space so narrow screens and larger fonts remain usable.
- The main settings page supports search with cross-page navigation, automatic positioning, and highlighting of matched settings. Search also indexes the custom Shuangpin page and expands collapsed groups; opening the page no longer grabs focus and pops up the keyboard, since the search box activates only after tapping its placeholder.
- "Keys and gestures" groups gesture settings and uses consistent labels for punctuation swipes and language-key long presses.
- The language-key picker groups built-in and custom Shuangpin schemes. The Rime schema list shows enabled schemas with the active entry selected.
- The popup and symbol-swipe mapping editors use a circular bottom-right FAB to add entries, and the last row remains scrollable above the button.
- Key, row, and macro editor dialogs preserve unsaved edits across screen rotation.
- Layout, key, font, and popup editors use state-aware save icons.
- The input bar includes a more semantic hide-keyboard icon for better visual clarity.
- With a Rime engine active, the status area offers default and Rime tab pages, switchable by tapping or swiping, with the active tab highlighted.
- UI details such as the input method picker, keyboard adjustment overlay, and floating-keyboard state persistence continue to be refined, and layout refresh is more stable when themes change.
- A toolbar customization key opens the button and icon customizer directly; KawaiiBar now uses LinearLayoutManager, keeping buttons equally wide and active states intact after holder reuse.
- A keyboard height adjustment overlay lets you drag the key height in place, and the height controls are part of the status-menu configuration.
- The status bar gained layout-file and keyboard-arrangement switches; the arrangement panel applies 26-key/18-key thumbnails immediately, with lazy preview loading and a bitmap cache.
- An app-language setting can follow the system or use a fixed language, refreshing the input service, native gettext catalogs, JS plugins, symbol catalogs, and standalone settings pages together.

### 6. In-app updates and version retrieval

- The About page includes a `Check for updates` entry that compares against the latest stable GitHub Release.
- When a new version is found, the app downloads an APK matching the current package name and device ABI, then lets the user start installation manually.
- Locally built and CI artifacts use a date plus short commit hash in their version segment to make issue tracing easier.
- Application and plugin update downloads show determinate progress and support canceling the current download.
- The About and Plugins pages use the same localized "Already on the latest version" message. Update downloads can reuse a cached APK with a matching name and size.

### 7. Multi-theme switching

- Multiple themes can be selected for both light mode and dark mode.
- Tapping the light/dark switch button cycles through the selected themes of the current mode.
- Each mode can keep multiple themes for fast visual switching.
- Theme editing provides explicit save, share, and import actions, while previews stay aligned with current keyboard behavior.
- Theme import tolerates unknown fields in foreign fork theme JSON, so third-party themes import smoothly.
- Theme previews support a horizontal theme-pool carousel; the theme list can toggle pool membership directly and smart-collapse groups, while duplicate cards and stale files left after deletion are cleaned up.
- Bundled themes load read-only from assets with background images, blur radius, and brightness; duplicating a bundled theme copies its background assets, and upgrades keep user-created themes.
- Button and icon themes are configurable separately: toolbar and key icons can use independent icon themes, the theme editor offers icon previews and palette tuning, and runtime windows refresh immediately.
- Keyboards gained a glass background (window blur), blur radius, opacity, and top corner radius, with unified key opacity settings.
- Clipboard search over image themes uses a frosted surface, and the theme list refreshes selection changes per payload instead of redrawing the whole list.

### 8. Preserving the Fcitx5 plugin architecture

- The main app still loads additional input engines or feature plugins through the plugin mechanism.
- Beyond the main app, this repository also includes plugins/components such as RIME, Anthy, UniKey, Thai, Hangul, Chewing, Sayura, Jyutping, and clipboard filtering/synchronization.
- Compatibility with external plugin installation and integration scenarios is preserved.
- The JS plugin subsystem is unified on a plugin + assistant architecture, with the plugins page split into Fcitx and JS tabs; the built-in AI Assistant runs as a JS app plugin, and voice plugins support uninstall, override upgrades, and custom tags.

### 9. JS plugins and the AI assistant

- The built-in AI Assistant runs as a JS app plugin and uses the JsApp host API for dialogs, editors, HTTP requests, panel layout, and input connections, with per-plugin grants such as network access.
- The AI assistant is a configurable key (hidden by default): tap to invoke, long-press for quick provider/model/effort settings, or swipe up for Polish / Translate / Ask / Settings.
- A brief-answer output mode was added; answers can be committed from the floating window or the expanded candidate area, and JS apps support sliders, auto-height multiline input, and resettable settings.
- The Translate purpose supports target languages (Auto / Simplified or Traditional Chinese / English, Japanese, Korean, French, German, Spanish, Russian); the legacy Chinese-to-English purpose migrates to Translate + English.
- Voice input supports both AIDL providers and JS voice plugins, ordered by preference; releasing hold-to-talk now finishes the session correctly and waits for the final recognition result.
- The plugin list shows bundled and imported plugins with read-only names; the details page centralizes tags and source import/export. Plugins support voice-tag grouping, uninstalling bundled plugins (they stay gone across upgrades), and override upgrades when importing the same ID.

### 10. Symbol panel and floating keyboard

- The Foxy-style symbol panel supports custom catalogs and a Korean character set. It defaults to a bottom category bar and also offers a left sidebar. Backspace follows the key icon theme. Exiting the symbol, emoji, or kaomoji panel returns to the letter keyboard.
- The emoji panel supports group, symbol, and keyword search with a recent group; emoji, symbol, and kaomoji catalogs can be imported and exported as JSON.
- General flag searches use the app language and recent selections to prioritize results. Expanded Pinyin emoji groups follow the order of their source words on the first page.
- The toolbar gained symbol-panel and voice-input shortcuts, with voice input as a regular button that supports active icons and the key theme.
- "Layout and split" was renamed to "Split and floating", and the complete floating-keyboard implementation is migrated and configurable separately from the split keyboard.
- Landscape, split, and floating-keyboard dimensions, system insets, and drag bounds were corrected; rotation now preserves the manually selected arrangement, symbol group, and keyboard-height state.

## Supported input methods

- English
- Chinese
  - Pinyin / Shuangpin / Wubi
  - Zhuyin / Bopomofo
  - Jyutping
  - Chewing
- Vietnamese
- Japanese
- Korean
- Sinhala
- Thai
- Custom RIME schemas

## Download

- GitHub Releases:
  [https://github.com/boomker/fcitx5-android/releases](https://github.com/boomker/fcitx5-android/releases)

If you only want to try the actively maintained version, the recommended choice is the official package from the Releases page.

If the main app is already installed, you can also download and install the latest stable package in-app via About -> Check for updates.

## Build

### Requirements

- Android SDK Platform 37 / Build-Tools 36.1.0
- Android NDK 28.0.13004108
- CMake 3.31.6
- `extra-cmake-modules`
- `gettext`

The repository uses the Gradle 9.9.3 Wrapper, compileSdk 37, and targetSdk 36.

The app currently supports Android 7.0 (API 24) and newer.

### Initialize repository

```sh
git clone git@github.com:boomker/fcitx5-android.git
cd fcitx5-android
git submodule update --init --recursive
```

### Build locally

```sh
./gradlew assembleDebug
```

To build only the clipboard sync plugin:

```sh
./gradlew :plugin:clipboard-sync:assembleRelease
```

To rebuild the built-in Chinese language model, see [`scripts/libime-lm/README.md`](./scripts/libime-lm/README.md).

Build tasks are compatible with the Gradle 10 task DSL, and native install tasks sharing a CMake build tree are serialized for stability with the configuration cache enabled.

## Who this fork is for

- Users who want to use a Fcitx5-based Android IME.
- Users who rely on RIME or multiple input-engine switching.
- Users who want bidirectional clipboard sync between phone and desktop.
- Users who want images, files, links, and text to work inside one unified clipboard workflow.

## Credits

- Upstream project:
  [fcitx5-android/fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)
- Fork and feature enhancement reference:
  [fxliang/fcitx5-android](https://github.com/fxliang/fcitx5-android)
- Contributors of Fcitx5, libime, fcitx5-chinese-addons, RIME, and related upstream projects
