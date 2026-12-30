# Swan Input Method

[简体中文](./README.md)

Swan Input Method is a deeply customized Android IME based on [Fcitx5 for Android](https://github.com/fcitx5-android/fcitx5-android).  
The current app name is `天鹅输入法`, and the main package name is `org.fxboomk.fcitx5.android`.

This fork mainly strengthens two areas:

- Clipboard workflow: it turns local clipboard, cross-device clipboard, and image/file clipboard handling into a more complete workflow.
- Prediction and extensibility: it keeps the Fcitx5 multi-engine architecture while further improving extensible scenarios such as the RIME plugin.

## Recent Updates

This update covers 21 non-merge commits from December 11 through December 16, 2026.

- **Preedit and candidate experience**
  - An optional syllable strip, off by default, works with full Pinyin and 18-key and 26-key Shuangpin. Each tap confirms the next syllable group in order, and long input scrolls with the cursor.
  - The horizontal candidate bar delays Shuangpin symbol candidates until they fit in the visible width.

- **Lua plugins and date/time**
  - The plugin page can manage and reload bundled Lua plugins, export their source, import overrides, and install Lua plugins from other authors.
  - Date, time, and timestamp shortcuts can be configured separately from format selection, and format order is adjustable.

- **Voice input**
  - Dictation can pause, resume, and finish from the keyboard. Recognized text can then be translated or polished; the toolbar waveform and interrupted recording behavior were also improved.
  - Bundled JavaScript speech recognition plugins and ASR model selection were updated.

## Highlights

### 1. Stronger clipboard workflow

- Browse local, other device, image/file, and keyword categories with search and separate history limits.
- Extract URLs, email addresses, and other useful text from long entries, then insert one result or copy them all. Image and file entries remain URI based where possible.
- A recently copied URL can briefly appear as a candidate in browser address fields.

### 2. Clipboard sync plugin

- Sync text, images, and files with OneClip, ClipCascade, or SyncClipboard, with automatic pulls and manual pushes.
- Includes reconnect handling, sync filters, file storage settings, and background controls.

### 3. Prediction and input-method extensibility

- Keeps the Fcitx5 multi-engine framework, including Pinyin, Shuangpin, and Wubi for Chinese input.
- Custom Shuangpin schemes have independent mappings, layouts, and learned ranking, plus adjacent-key correction. The [Shoudao example](./samples/user-config/shuangpin/shoudao.ini) can be imported directly.
- The optional syllable strip works with full Pinyin and 18-key or 26-key Shuangpin, confirming the next syllable group on each tap. See the [Shuangpin guide](./SHUANGPIN_18_KEYS.md#英文候选与长词提示) for English candidates and long completions.

### 4. Keyboard layout and popup sharing

- Edit keys, key widths, gestures, and popups, then share multiple layouts and presets through QR codes, JSON, or ZIP files.
- The [18-key guide](./SHUANGPIN_18_KEYS.md) covers its layout and input behavior.
- In 18-key Shuangpin, long-press a candidate and release to pin it or remove its pin. Pins apply only to the same scheme, key groups, and input sequence.
- In 26-key full Pinyin and Shuangpin, long-press a candidate and choose “Pin candidate” or “Unpin candidate”. Pins are saved separately for each scheme and input code, independently of 18-key pins.
- Unpinning an existing or imported custom phrase hides its entry only for that scheme and code. The same text can still appear as a regular candidate. The original phrases and their order stay intact. Use the custom phrase settings to edit or delete an entry.

### 5. Toolbar and UI customization

- Customize toolbar buttons and icons, keyboard height, and keyboard arrangement; the candidate bar adapts to available space.
- Settings search can locate options across pages, and the app language can follow the system or stay fixed.

### 6. In-app updates and version retrieval

- Check for stable GitHub releases in About, download an APK for the current app and device, and confirm installation in Android.
- Local and CI version strings include the date and short commit hash for build tracing.

### 7. Multi-theme switching

- Keep multiple themes for light and dark modes and switch between them; themes can also be shared or imported.
- Configure key and icon themes separately, with custom keyboard backgrounds, blur, opacity, and corner radius.

### 8. Preserving the Fcitx5 plugin architecture

- Integrates input methods and feature plugins such as RIME, Anthy, and Chewing. RIME supports independent data directories that can be created, switched, and imported for deployment.
- The Lua manager can manage bundled plugins, export source, import overrides, and install other plugins. See the [Lua plugin guide (Chinese)](./docs/LUA_PLUGINS.md).

### 9. JS plugins and the AI assistant

- The AI Assistant runs as a JS app plugin for questions, translation, and polishing, with configurable providers and models.
- Voice input can use AIDL or JS recognition services, with pause, resume, keyboard finish, and translation or polishing actions for recognized text.

### 10. Symbol panel and floating keyboard

- Symbol, emoji, and kaomoji panels support custom catalogs, search, import, and export, with categories at the bottom or in a left sidebar.
- Split and floating keyboards can be configured separately, and the selected arrangement and size survive screen rotation.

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
