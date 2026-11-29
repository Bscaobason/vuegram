# AGENTS.md

Notes for coding agents working on VueGram TV. People should start with `README.md`.

## Layout

| Path | What it is |
|---|---|
| `app/src/main/java/com/vuegram/` | The app (Kotlin). Namespace `com.vuegram`, applicationId `com.basoncao.vuegramtv`. |
| `.../data/library/` | `LibraryRepository` (chats, videos, messages, search over TDLib), `MessageMapper`, `MessageFeed` (message cards), pinned and hidden chats. |
| `.../data/settings/` | `AppSettings`: Show people and Show messages (both off by default). |
| `.../data/diagnostics/` | `CrashLog`: the last crash, kept on the TV for Settings; never sent anywhere. |
| `.../core/` | `TdLibClient` (the one TDLib client, its updates and connection state), `Errors` (TDLib errors in plain words), `Texts`, `AppLanguage`. |
| `.../data/login/` | `Login` (TDLib's sign-in as one state: keys, QR, phone, code, password), `ApiKeys`, `KeyDrop` (the short-lived phone page for the API keys). |
| `.../presentation/onboarding/` | `OnboardingFragment`: welcome, API keys, sign-in. |
| `.../data/history/` | `WatchHistory`: resume positions and watched videos (SharedPreferences, on the TV only). |
| `.../data/stream/` | `TdStreamServer` (TDLib -> `http://127.0.0.1` with byte ranges) and its keep-alive service. |
| `.../data/update/`, `.../presentation/update/` | The update check against GitHub releases (`Updates`), PackageInstaller (`Installer`) and their dialogs. |
| `.../presentation/library`, `/chat`, `/settings` | The screens. `chat` shows a video grid or (Show messages) a message list, the photo viewer, and "Search all channels" results. |
| `.../presentation/phone/` | The phone screens: `PhoneMainActivity` (the phone's launcher, bottom tabs), `PhoneLibraryFragment` (touch library, two panes when unfolded), `PhoneChatFragment` (touch video grid / message list), `PhoneDownloadsFragment` (the exported videos), `DownloadedFiles` (the MediaStore listing), `PhoneLayoutMode` (single / two panes / Flex Mode), `PhoneOnboardingFragment` (the phone's login screen). |
| `.../presentation/ui/` | `FocusRing`/`FocusHighlight` (focus highlight), `GlowView`, `Backdrop` (the softened picture behind the top), `SkeletonView` (loading placeholders), `ExpandingSearch`, `ToggleSwitch`, `Motion` (the three animation speeds), `Images` (thumbnails and colours), `StatusText` (errors and the connection pill). Text sizes come from the six-step scale in `res/values/dimens.xml`. |
| `app/src/main/java/org/drinkless/tdlib/` | TDLib's Java bindings. Never rename or move this package: the native `libtdjni.so` binds to these exact class names. |
| `app/src/main/jniLibs/` | TDLib (with OpenSSL) built from source by `scripts/build-tdlib.sh` at a pinned commit; checksums in THIRD_PARTY_NOTICES.md. Never drop in a prebuilt `.so` from elsewhere. |

## Rules

- **Never send TDLib requests in bursts.** Search, history and message lookups go one after another. Firing a few
  searches on each of dozens of chats at once earns `FLOOD_WAIT` / `-429` from Telegram, and the list stays empty.
- **Groups and channels by default.** Private chats with people and Saved Messages are listed only when the viewer
  turns on Settings › Show people; bots and deleted accounts are never listed. Secret chats are never shown.
- **New behaviour is off by default** and turned on in Settings, like Show people and Show messages.
- **Streams are not storage.** Whatever TdStreamServer downloads is deleted on return from the player, on the next
  video and once per process at start (`clearVideoCacheOnce`). Keep it that way. The one exception is an explicit
  offline download (`VideoDownload`): it copies a finished file out of TDLib's cache to Downloads/VueGram TV, and only
  that exported copy survives. Never keep a streamed video by skipping the delete.
- **Progressive stream cache (Faster streaming).** With Settings › Faster streaming on, TdStreamServer downloads
  the video playing ahead of the playhead, up to 16 MB ahead, chained one 2 MB chunk at a time on its single prefetch
  thread (`chainPrefetch`, gated by `shouldPrefetchAhead`: stops below 500 MB free space). With the toggle off, only
  the next chunk is warmed, as before. The warmed bytes are still cache, not storage — the delete above still applies.
  Keep the gate in the pure function and its unit test (`StreamCacheTest`); don't scatter free-space checks through
  the server.
- **Stream failures retry once, then ask.** A stream error first restarts the player once on its own (`onStreamError`, 1.5 s later); only when that fails too does the "Video đã ngừng tải" dialog offer Try again — which restarts the player cleanly from the same spot, never the errored player. A container error, or an end, before the video has ever played is a load failure too, not a codec problem: it gets the same retry, never mpv. TdStreamServer waits up to 5 s for TDLib to be connected and then fails fast with a 503, so a dead Telegram connection never stalls the player past its own timeout or holds the read lock for the whole download timeout.
- **No bots or third-party servers** for playback, and no analytics or crash reporting services. The crash log stays
  on the TV. Nothing is backed up by Android (`allowBackup="false"`, `res/xml/data_extraction_rules.xml`): the TDLib
  session and API keys must never leave the TV.
- **The key-drop page stays tight:** home-network address only, 128-bit random path, one small form, closes after
  the keys arrive, on leaving the screen or after 10 minutes; no scripts. Don't add routes or widen any of these.
- **Errors reach the viewer** in plain words (`StatusText.error`) with a Try again button; never retry in a loop.
- **Don't use "Telegram" or the paper-plane logo** in the app's name or icon (Telegram's API terms).
- Playback is `PlayerActivity` (Media3) by default; it checkpoints the position every 30 s and records it on leaving.
  Plain HTTP is allowed only to `127.0.0.1` (`res/xml/network_security_config.xml`); keep it that way.
- mpv is the fallback, opened for a result (`playerLauncher`, no `FLAG_ACTIVITY_NEW_TASK`): it reports
  `position`/`duration` in ms on Back, nothing at the end of the video. See
  http://mpv-android.github.io/mpv-android/intent.html

- **Updates stay verified.** An update is installed only when its SHA-256 matches the release's `.apk.sha256` and its
  signing certificate equals the installed app's. Don't loosen either check, and never commit the release key,
  `signing.properties` or anything from `dist/`. Releases are made with `scripts/release.sh` (see the README).

## Phone UI

One app, two interfaces, same package and signature: the TV keeps `MainActivity` (Leanback launcher only) and its
remote-driven screens; a phone opens `PhoneMainActivity` (the plain launcher). Never put TV focus or D-pad handling in
the phone screens, and never put touch-only behaviour in the TV screens — each activity owns its own.

- **Routing.** `PhoneMainActivity` mirrors `MainActivity`'s Login flow (onboarding until Ready, then the library) and
  has its own `playerLauncher` for mpv. Its content container deliberately keeps the id `main_browse_fragment`, so
  `SettingsFragment`, `AboutFragment` and `PhotoViewerFragment` work there unchanged. `AppRestart` picks the activity
  with `DeviceForm.isTelevision` (Leanback feature or TV uiMode): the launcher intent alone would open the phone's
  entry on a TV.
- **Foldables.** `phoneLayoutMode(smallestWidthDp, hinge)` is the one decision: under `DeviceForm.WIDE_SMALLEST_DP`
  (600dp) smallest width is one column, 600dp and up is two panes, a half-opened horizontal hinge stacks the panes
  (Flex Mode). The threshold lives in `DeviceForm` alone — it is also the number the two-pane layout
  (`layout-sw600dp`) keys on — so the mode and the layout can never disagree. It takes the *smallest* width on
  purpose: a folded phone turned sideways stays one column, as approved. The phone activity declares `configChanges`
  for every fold-related change, so folding or unfolding never restarts it (and never stops the player, which is its
  own activity with its own `configChanges`).
  The library's *view* is re-inflated across the one-column/two-pane boundary to pick the right layout; the chats
  and the open chat are kept in fields and shown again. `androidx.window` (`WindowInfoTracker`, `FoldingFeature`)
  reports the hinge; without a folding feature the phone is flat and width decides. Keep the decision in the pure
  function and its unit test — don't scatter width checks through the fragments.
- **Reuse.** The phone screens reuse the data layer as-is (`LibraryRepository`, `WatchHistory`, `PinnedChats`,
  `HiddenChats`, `VideoDownload`, `AppSettings`, `Login`), the adapters (`VideoCardAdapter`, `MessageFeedAdapter`),
  the player (`PlayerActivity`, plus tap-to-toggle its overlay) and `SettingsFragment`. `OnboardingFragment` is
  NOT reused — the phone has its own login screen, below. The TV's
  focus machinery, hero backdrop and shelves stay in the TV screens; the phone pages with a scroll listener instead
  of focus. The phone library skips the TV's folder tabs and per-channel rows: one list, pinned first.
- **Downloads tab.** `DownloadedFiles` lists the exported videos from MediaStore (`Download/VueGram TV`, newest
  first); below Android 10 it lists the app's own Downloads folder and shares files through the `FileProvider`. Tap
  plays the copy in VueGram's own player (`PlayerActivity.intentForLocal`, by its content URI), long press deletes
  the exported file. A download still running is not listed
  yet — its title and progress show in the note above the list (from `VideoDownload.current`, polled twice a second),
  and it appears when it finishes. A chat recreated mid-download re-attaches its progress dialog the same way the TV
  chat does (`reattachDownload`).
- **Onboarding on the phone.** `PhoneOnboardingFragment` is a new login screen for the phone, not the TV's
  `OnboardingFragment` reused: the TV's layout is a wide two-column screen (a big QR code with the instructions
  beside it), which squeezes into a column a word wide on a narrow phone. The phone's is one column that scrolls
  (`fragment_phone_onboarding.xml`, full-width fields and buttons, `adjustResize` on the activity so the keyboard
  never covers the fields): the API keys are typed first, the phone number and code are the main flow, and the QR
  code is a small (180dp) secondary option — this phone can't scan a code shown on itself, it needs Telegram on a
  second device. The login state machine is the same (`Login.state`, same error texts); `Login.preferPhoneLogin()`
  remembers the phone-first choice before TDLib asks, so the QR code never shows unasked. The TV's onboarding is
  untouched, including its KeyDrop page. What the viewer typed mid-sign-in survives a restore the same way the TV's
  does (`shouldDropSavedState` in `PhoneMainActivity`).

## Checking a change

`./gradlew testDebugUnitTest lintDebug assembleDebug` must pass, as CI runs it (`.github/workflows/ci.yml`). Lint
stays at zero errors; `app/lint.xml` lists the few checks turned off, each with its reason. Unit tests are in
`app/src/test` (TdApi objects can be built in tests, but their `toString()` is native, so never print them). UI changes are checked on a real TV with screenshots (D-pad from every edge,
Back from each screen). Hebrew and English titles both occur: keep text `viewStart`-aligned and isolate mixed-language
strings with `BidiFormatter`.
