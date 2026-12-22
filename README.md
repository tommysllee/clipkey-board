# ClipKey — Custom Android Keyboard

**ClipKey** (`com.tsl.clipkey`) is a lightweight, bilingual (Indonesian & English) custom Android IME keyboard with an integrated smart clipboard manager, inline clip editor, and optional Firebase cloud sync.

- **Latest Version:** `v2.6.24` (`versionCode 36`)
- **Platform:** Android (`minSdk 24` / Android 7.0+, `targetSdk 34`, `compileSdk 34`)
- **Language:** Kotlin + Gradle Kotlin DSL (JVM 17)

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

## Project Structure

```text
app/
├── build.gradle.kts
├── google-services.json
├── proguard-rules.pro
└── src/main/
    ├── AndroidManifest.xml
    ├── assets/
    │   └── dict_bilingual.txt
    ├── java/com/tsl/clipkey/
    │   ├── ClipKeyImeService.kt
    │   ├── ClipboardEntityExtractor.kt
    │   ├── ClipboardItem.kt
    │   ├── ClipboardSyncManager.kt
    │   ├── DictEntry.kt
    │   ├── LanguageModelManager.kt
    │   ├── MainActivity.kt
    │   ├── MonoIconView.kt
    │   └── PrefsManager.kt
    └── res/
        ├── drawable/
        ├── mipmap-*/
        ├── values/strings.xml
        └── xml/method.xml
build.gradle.kts
gradle.properties
settings.gradle.kts
```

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
