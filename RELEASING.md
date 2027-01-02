# Releasing Search for Android

How to make a signed build and put it on Google Play. The store texts are in
[`fastlane/metadata/android`](fastlane/metadata/android) (English and French), in the layout
fastlane and most Play tools read; they can also be pasted into the Play Console by hand.

## Before the first release: three decisions

These can't be undone, or not easily, so the owner of Search should make them.

1. **Who publishes.** The listing needs a Google Play developer account. An organization account
   suits Office Commun; a *personal* account made after 13 November 2023 must first run a closed
   test with at least 12 testers, opted in for 14 days in a row
   ([Google's rule](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en)).
2. **The application ID.** It is `com.searchbrowser.android` (`app/build.gradle.kts`). Once an app
   is published its ID can never change. The iPhone app's identifiers start with
   `com.officecommun.search`; if Android's should match, change it before the first upload.
3. **YouTube's ads.** Blocking ads on web pages is what several browsers on Play do, but Search
   also rewrites YouTube's player data to skip its ads. Play's
   [Device and Network Abuse policy](https://support.google.com/googleplay/android-developer/answer/9888379?hl=en)
   disallows apps that "access or use a service or API in a manner that violates its terms of
   service". Whether that applies here is a judgement for the publisher. The careful choice for the
   Play build is to leave it out or off by default; the store texts here don't mention it.

## The key

Make an upload key once, outside the repository, and keep a copy somewhere safe:

```bash
keytool -genkeypair -v -keystore ~/search-upload.jks -alias upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Then a file `keystore.properties` at the root of the repository. It is in `.gitignore`, as are
`*.jks` and `*.keystore`: never commit any of them.

```properties
storeFile=/Users/you/search-upload.jks
storePassword=…
keyAlias=upload
keyPassword=…
```

In CI, set `SEARCH_STORE_FILE`, `SEARCH_STORE_PASSWORD`, `SEARCH_KEY_ALIAS` and
`SEARCH_KEY_PASSWORD` instead. With neither, release builds still work and come out unsigned.

Google Play signs what people install with a key it keeps (Play App Signing, automatic for a new
app). The upload key only proves the bundle came from you, and can be reset if it is lost.

## Each release

1. Raise `versionCode` (by one or more, always) and `versionName` in `app/build.gradle.kts`.
2. Say what changed in `fastlane/metadata/android/<language>/changelogs/<versionCode>.txt`
   (500 characters at most).
3. If startup or the main screens changed much, make the Baseline Profile again, with an emulator
   or phone on Android 13 or later connected:

   ```bash
   ./gradlew :app:generateBaselineProfile
   ```

   It drives the app through its first minute (`baselineprofile/…/Journey.kt`) and writes
   `app/src/release/generated/baselineProfiles`, which is committed. To see what it is worth, on a
   real phone:

   ```bash
   ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=com.searchbrowser.android.baselineprofile.StartupBenchmark
   ```

4. Test and build:

   ```bash
   ./gradlew testDebugUnitTest lintDebug bundleRelease assembleRelease
   ```

   The bundle for Play is `app/build/outputs/bundle/release/app-release.aab`. Try the minified APK
   next to it on a phone before uploading: R8 changes what runs, and the debug build doesn't show it.
5. Keep `app/build/outputs/mapping/release/mapping.txt` with the release. The bundle carries it to
   Play too, which makes crash reports readable.
6. In the Play Console: internal testing first, then closed testing, then production, rolled out to
   a share of people at a time.

## Play Console answers

The facts the forms ask about, from the code as it is now. Whoever publishes signs for them, so
check them again if the app has changed.

**Target API.** 36 (Android 16), which Play requires of new apps and updates since 31 August 2026.

**Privacy policy.** Required even when nothing is collected. [`PRIVACY.md`](PRIVACY.md) is a draft;
it needs a public address and a way to get in touch.

**Data safety.** Search has no server, account, analytics, ads or crash reporting.

| What | Where it goes | Suggested answer |
|---|---|---|
| Pages, cookies, sign-ins | The sites themselves, from a web view showing the open web | Not declared: Google exempts "a webview in which users are navigating the open web" |
| History, bookmarks, tabs, settings | Stay on the phone | Not declared: processed only on the device |
| Words typed in the address field | As they are typed, to the chosen search engine, for suggestions. On by default, never in private tabs, switched off in Settings | Declare *App activity › In-app search history*: shared, for app functionality, optional. This is the cautious reading |
| Pins, bookmarks, settings, open tabs, with sync on | A folder the person picks. Off by default | User-initiated; not declared |
| Location, camera, microphone | Only to a site the person allows, each time it asks | Part of the open web, as above |

Encrypted in transit: pages go over `https` unless the person opens an `http` address, which a
browser has to allow. Deletion: everything is on the phone, under Settings.

**Permissions.**

| Permission | Why |
|---|---|
| `CAMERA`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS` | Video calls and recording on sites the person allows |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Maps and the like on sites the person allows; only while in use, approximate is enough |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `VIBRATE` | Loading pages, saying when offline, touch feedback |

From 27 January 2027, an app that targets Android 17 (API 37) needs a declaration in the Console to
ask for precise location ([policy](https://support.google.com/googleplay/android-developer/answer/9888170?hl=en)).
That comes with the next target, not this one.

**Content rating.** A browser shows whatever the web has: say so in the questionnaire.
**Ads:** none. **App access:** nothing needs signing in. **Category:** Communication, where browsers are.

## Pictures

In `fastlane/metadata/android/en-US/images`. Play requires an icon (512 × 512), a feature graphic
(1024 × 500) and at least two screenshots; four or more at 1080 pixels or wider can be recommended.
