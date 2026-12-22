# ClipKey — Custom Android Keyboard

**ClipKey** (`com.tsl.clipkey`) is a lightweight, bilingual (Indonesian & English) custom Android IME keyboard with an integrated smart clipboard manager, inline clip editor, and optional Firebase cloud sync.

- **Latest Release APK:** [`ClipKey-v2.6.25.apk`](https://github.com/tommysllee/clipkey-board/releases/download/v2.6.25/ClipKey-v2.6.25.apk) (`v2.6.25`, `versionCode 37`, signed release APK — 3.88 MB)
- **Source Code on `main`:** `v2.6.24` (`versionCode 36`) *(will be updated once the v2.6.25 source archive is uploaded)*
- **Platform:** Android (`minSdk 24` / Android 7.0+, `targetSdk 34`, `compileSdk 34`)
- **Language:** Kotlin + Gradle Kotlin DSL (JVM 17)

## What's New in `v2.6.25` (`versionCode 37`)
Comprehensive anti-sticky-key fixes across character, Shift, Backspace, and Enter keys:
- **Stuck `altPopup` (period `.` and character keys):** Added `dismissAltPopupNow()` inside `cancelActiveKey()`, cleared popup tracking state, and handled `ACTION_POINTER_UP` on character keys.
- **Sticky Shift (`shiftHeldDown`):** Added `shiftPointerId` tracking, `ACTION_POINTER_UP` handling, `onViewDetachedFromWindow()` reset, `cancelActiveKey()` on `ACTION_DOWN`, and a 2.5s `shiftWatchdogRunnable`.
- **Runaway Backspace auto-delete:** Added `backspacePointerId` matching on `ACTION_POINTER_UP`, a 45-repeat safety cap (~2.7s max per hold), and auto-stop after 2 consecutive empty checks before cursor.
- **Sticky Enter repeat:** Added `isEnterDown`, `enterSessionId`, `enterPointerId`, `activeEnterView`, `stopRepeatEnter()`, `onViewDetachedFromWindow()` cleanup, `ACTION_POINTER_UP`, and a 20-repeat safety cap.

## Highlights & Features

### Inline Clipboard Editor (`v2.6.24`)
- **Vertically scrollable editor:** Long clipboard entries scroll smoothly inside the inline edit bar (`ScrollView`) and auto-scroll to keep the active cursor line in view.
- **Tap-to-place cursor:** Tap anywhere in the clip text or shortcut field to place the accent-colored cursor (`|`) directly at that character position.
- **Mid-text editing:** Typing, **Enter** (newline), and **Backspace** operate directly at the cursor position instead of appending/deleting only at the end.
- **Spacebar glide cursor:** Slide horizontally across the spacebar in Edit Clip mode to move the cursor left or right character by character.

### Smart Clipboard Manager
- **Auto-expiry for temporary clips:** Unpinned clips without a shortcut stay in the *Recent* section (`Terbaru · hilang 1 jam`) with a remaining-minutes indicator and expire automatically after 1 hour.
- **Entity auto-capture:** Detects and captures URLs, emails, monetary amounts, and phone numbers (`ClipboardEntityExtractor.kt`).
- **Pinning & shortcuts:** Pin frequently used snippets or attach text shortcuts for quick expansion; odd/single clipboard cards use full-width `WRAP_CONTENT` layout (`v2.6.23`).
- **Swipe-to-delete:** Quick swipe gesture with bilingual inline confirmation (`v2.6.22`).
- **Optional Firebase sync:** Sync clips across devices via Firebase Auth + Firestore (`ClipboardSyncManager.kt`).

### Bilingual Typing Experience
- **93,899-word bilingual dictionary** (`app/src/main/assets/dict_bilingual.txt`) with typo correction and split-word detection.
- **Active language indicator:** Spacebar switches clearly between `EN • ID` and `ID • EN`.
- **Gboard-style Shift:** Case cycling and hold-Shift chord typing.
- **Quick Tools (`⊞`), adaptive Enter, and multi-row long-press.**
- **Reliability guards:** Backspace auto-repeat guard and 750ms stuck key preview watchdog (`v2.6.20`).
- **Live bilingual Settings UI:** Changes reflect immediately without restarting the keyboard.

## Build & Signing

1. Open the project in Android Studio (or use Gradle CLI with JDK 17 and Android SDK 34).
2. Configure release signing via environment variables (no keystore or passwords are committed to this repository):
   ```bash
   export KEYSTORE_PATH=/path/to/clipkey-release.jks
   export KEYSTORE_PASS=your_store_password
   export KEY_ALIAS=clipkey
   export KEY_PASS=your_key_password
   ```
3. Build:
   ```bash
   ./gradlew assembleRelease
   ```
   If `KEYSTORE_PATH` is not set, Gradle skips release signing so you can still sync and build debug APKs with `./gradlew assembleDebug`.
