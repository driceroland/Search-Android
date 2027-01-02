# Search for Android

> **Status: early, community-built.** This port was contributed by [@lymanballif](https://github.com/lymanballif) and is being reviewed and tested by the Search team. It is not on the Play Store yet, and no build here is official. Issues and pull requests are welcome.

A small, fast, quiet native Android browser built with **Kotlin + Jetpack Compose + Android System WebView (`androidx.webkit`)**, a port of [Search for iPhone](https://github.com/driceroland/Search-iOS). It does nearly all of what the iPhone app does, and a few things of its own: see [what differs](#what-differs-from-the-iphone).

## Architecture

- **100% Native Kotlin + Jetpack Compose** — zero cross-platform bridges, hardware-accelerated `graphicsLayer` gesture animations, isolated `ChromeState` for 120Hz scroll folding without screen-wide recompositions.
- **Android System WebView (Chromium/Blink) + `androidx.webkit`** — uses the system Chromium engine already on every Android phone for instant cold starts, tiny R8-minified APK footprint, native V8/Blink speed, `WebViewCompat.addDocumentStartJavaScript` for zero-flash script injection before first paint, and `ProfileStore` for isolated Private Tabs.
- **Lazy Tab Restoration** — restored tabs keep their title, favicon, JPEG snapshot, and saved WebView back/forward bundle without creating a WebView process until selected.

## What it does

- **One Pill, Gesture-First Navigation** (`ui/Pill.kt`, `ui/BrowserScreen.kt`):
  - Tap to open the lifted address/search **Field** above the keyboard.
  - Drag sideways to walk between tabs with live snapshot peeking (drag past the last tab for a new tab).
  - Swipe up to lift the **Tabs Sheet** (Back morphs into Bookmarks, Pill into New Tab, Tabs into Other Devices).
  - Long-press for the **Held Menu** (Address card, Back/Forward with long-press tab history, Copy, Reload/Stop, Share, Pin, Bookmark, Find on Page, Reader, Hide Elements, per-site Text Size, Paste & Go, Site Settings, Print / Save as PDF, Close Tab).
  - Long-press Back for tab history, long-press Tabs for New Tab / New Private Tab / Close All, long-press `"New tab"` in the Tabs Sheet for New Private Tab & Recently Closed.
  - Smooth scroll-folding into a compact capsule (with constant fixed-element clearance so bottom bars never jump), optional full hide while scrolling, optional inline Reload/Stop and Fire button.
- **Smart Field & Start Page** (`ui/Field.kt`, `data/Address.kt`, `data/Engine.kt`, `data/SiteSearch.kt`, `data/History.kt`):
  - 9 search engines (Google, DuckDuckGo, Bing, Ecosia, Startpage, Kagi, Brave Search, Qwant) + custom `%s` URL template, query editing on search result pages, and live OpenSearch/Qwant suggestions (disabled in private tabs).
  - 16 built-in **Site Search** chips (Reddit, YouTube/`yt`, X, ChatGPT, Claude, Perplexity, Wikipedia/`wiki`, GitHub/`gh`, Stack Overflow/`so`, MDN, region-aware Amazon, Google Maps, IMDb, Spotify, Figma Community) triggered by tap or double-space.
  - Frecency history ranking, inline greyed completion, open-tab `"Switch"` suggestions, bookmark matches, 4-column Bookmarks & Often Visited Start Page, optional swipeable all-bookmarks page, and local Photo Picker Wallpaper.
- **Tabs Sheet & Adaptive Tablet/Foldable Sidebar** (`ui/Sheet.kt`, `ui/Sidebar.kt`):
  - 3 view modes: **Cards** (adaptive grid, swipe left to close), **Large Cards** (horizontal deck, swipe up to close), and **List** (swipe left to close, swipe right to pin).
  - Balanced **Pinned Tabs** rows (max 4 per row, fuller rows first; closing resets to `pinHome`), drag-to-reorder tabs & pins, Private Tabs switcher with native **BiometricPrompt** lock, Recently Closed tabs (up to 20), Close All, and automatic left Sidebar on wide screens (`>= 700dp × 500dp`).
- **Built-in Content Engines**:
  - **Shield** (`engine/Shield.kt`): network-level blocking of 44 third-party ad/tracker domains in `shouldInterceptRequest` + cosmetic CSS hiding (ad slots, Reddit promoted posts, Google search ads) + per-site pause.
  - **YouTubeAds** (`assets/js/youtube_page.js`, `youtube_skipper.js`): document-start ad-schedule stripping, SABR fix, and fallback ad muting.
  - **Reader Mode** (`assets/js/reader.js`): clean article extraction with light/dark serif typography.
  - **Dusk** (`engine/Dusk.kt`, `assets/js/dusk_engine.js`): smart 48px luminance detection + oklch relative-color dark engine for light sites + per-site overrides.
  - **Hide Elements / Zap** (`data/Sites.kt`, `ui/ZapBar.kt`, `ui/SiteSheet.kt`): interactive tap-to-outline element picker with Wider / Narrower / Hide / Undo, persisted per-site CSS rules, and tap-to-peek restoration in Site Settings.
- **Peek, Swipe Anywhere, Downloads, Web Apps, Sync & Android Native**:
  - Long-press any web link for a live scrollable **Peek** card (`ui/Peek.kt`).
  - Optional **Swipe Anywhere** back/forward with floating chevron bubble (`engine/SearchWebView.kt`, `ui/Stage.kt`).
  - In-app **Downloads** to Android MediaStore with circular progress ring button (`data/Downloads.kt`, `ui/DownloadButton.kt`).
  - **Web apps** (`browser/Install.kt`, `WebAppActivity.kt`): install a site on the home screen from its web app manifest, each in its own window and recents entry, with its place in the share sheet when it takes shares.
  - **Sync through a folder** (`data/Sync.kt`, `data/SyncMerge.kt`): pins, bookmarks and a few settings, with Search on the Mac. See [Sync](#sync). Open tabs go between Android phones, in **Other Devices** (`ui/OtherTabsSheet.kt`).
  - Default Browser via `RoleManager.ROLE_BROWSER`, App Launcher Shortcuts (New Tab / New Private Tab), Hardware Keyboard Shortcuts (`Ctrl`/`Meta`, including `Ctrl+Shift+D` Dusk toggle), automatic status-bar & navigation-bar contrast following each page's top/bottom colours, English & French localization (`design/Strings.kt` + `values-fr/strings.xml`), Android Picture-in-Picture & Fullscreen video rotation, Print / Save as PDF, and Predictive Back.

## What differs from the iPhone

- **No iCloud.** The iPhone syncs with the Mac through iCloud, which Android apps can't take part in. Android syncs through a folder instead (below), so open tabs don't reach a Mac or an iPhone.
- **Chromium, not WebKit.** Pages are drawn by Android System WebView, so a site can look or behave differently from the iPhone.
- **Only here:** web apps, installed on the home screen and in the share sheet, and sync through a folder.
- **Not here:** Handoff and Liquid Glass, which are Apple's.

Everything else in the iPhone app's Settings is in Android's.

Found something else that's missing? Please open an issue.

## Sync

Android takes part in the Mac's own **Sync Macs through a folder** (Settings › General › Sync and other devices), file for file:

1. Have a folder that is on both, kept in step by an app such as [Syncthing](https://syncthing.net). Android's folder picker only offers folders on the phone and those of apps that allow it, so a cloud drive's app may not appear there.
2. On the Mac, turn on *Sync Macs through a folder* and choose it.
3. On the phone, Settings › Sync, and choose the same folder.

Pins, bookmarks, the search engine and light or dark then go both ways. A Mac that also syncs with iCloud carries them on to an iPhone. The phone shows one space's pins at a time; pin folders, pins shown in every space, and spaces' colours stay as the Mac has them. Something missing on the phone is never taken for a deletion: only what you remove by hand is removed elsewhere.

The files aren't encrypted. History, passwords, site data and private tabs are never in them.

## Building

```bash
./gradlew testDebugUnitTest assembleDebug
./gradlew assembleRelease
```

Install on a connected Android device or emulator:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Signing, the Baseline Profile and Google Play are in [RELEASING.md](RELEASING.md).
