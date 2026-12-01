# AGENTS.md

Notes for coding agents working on VueGram TV. People should start with `README.md`.

## Layout

| Path | What it is |
|---|---|
| `app/src/main/java/com/vuegram/` | The app (Kotlin). Namespace `com.vuegram`. Two flavors (Gradle product flavors, dimension `device`): `tv` is VueGram TV, applicationId `com.basoncao.vuegramtv`; `phone` is VueGram, applicationId `com.basoncao.vuegram`. Shared code stays in the main source set; each flavor adds only its launcher activity and manifest (`app/src/tv`, `app/src/phone`). |
| `.../data/library/` | `LibraryRepository` (chats, videos, messages, search over TDLib), `MessageMapper`, `MessageFeed` (message cards), pinned and hidden chats. |
| `.../data/settings/` | `AppSettings`: Show people and Show messages (both off by default). |
| `.../data/diagnostics/` | `CrashLog`: the last crash, kept on the TV for Settings; never sent anywhere. `LogShare`: the log file Settings › Send log shares (header, crash report, own logcat) — only when the viewer shares it. |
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
  the server. Every DownloadFile for streamed video goes through `DownloadCoordinator` (one in-flight download per
  file id): a player read and a prefetch for the same video share the running download instead of starting a
  competing one — TDLib cancels the earlier download when a second one starts, which used to leave the player with
  a 206 and an empty body (1.4.2). `handle()` also reads the first part before sending headers, so a failed first
  read answers 503 instead of a 206 with an empty body.
- **Stream failures retry once, then ask.** A stream error first restarts the player once on its own (`onStreamError`, 1.5 s later); only when that fails too does the "Video đã ngừng tải" dialog offer Try again — which restarts the player cleanly from the same spot, never the errored player. A container error, or an end, before the video has ever played is a load failure too, not a codec problem: it gets the same retry, never mpv. Every close goes through `finishPlayer(reason)`, so the event log always says which path closed the player and why (and the stream diagnostics when the video never played); mpv returning without playing while the built-in player never played falls back to the built-in player (the silent retry, then the dialog) instead of closing — a decoder error that ended in mpv and an instant mpv return used to vanish as "player closed without ever playing" (1.4.2, file=2253). TdStreamServer waits up to 5 s for TDLib to be connected and then fails fast with a 503, so a dead Telegram connection never stalls the player past its own timeout or holds the read lock for the whole download timeout. On a slow connection the first bytes are what the player waits on, so the first chunk is small (512 KB, `FIRST_CHUNK`) and the player's read timeout is 30 s (`STREAM_READ_TIMEOUT_MS`, not Media3's 8 s default) — a 2 MB first chunk on mobile data outlasts the default timeout and the player gives up before a single frame. The stream server is this device, so the player's HTTP connection to it never goes through a proxy (`LoopbackProxy`, installed once at app start: the process-wide `ProxySelector` answers `NO_PROXY` for 127.0.0.1 and localhost and delegates everything else to the selector that was there before — Media3's HTTP source offers no hook of its own, its only constructor is private): HttpURLConnection honours the system proxy, and a carrier or VPN proxy that tries to reach 127.0.0.1 from outside fails at once (2001 at 0ms) while TDLib's raw sockets work. `TdStreamServer.start()` also probes its own socket in the background with a plain-socket HEAD (a bogus token gets a 404, which is the proof it answered) and records the result in `StreamDiagnostics.lastServerProbe`, printed in Send log — so a still-failing player can be told apart from a device that blocks loopback itself. The probe is off the main thread on purpose: `start()` is called from a tap, and a socket connect there throws `NetworkOnMainThreadException` and crashes the app (1.3.3 did exactly that); the result just lands in the log a moment after playback starts, and a probe failure of any kind is recorded, never thrown. `start()` also writes a `probe=pending` record first, so a death in the moments after it still leaves a trace. The last stream failure is kept in `StreamDiagnostics.lastFailure` (player error code, TDLib state, file, server probe) and printed in Send log, so the next failure can be read instead of guessed. Both values are written to disk (`last_stream.txt`, via `DiagnosticsStore`) on every record and loaded at app start, so they survive a restart: an in-memory-only record died with the process and the next log came back empty. Every player error is recorded, not just stream ones — a decoder error that ends in mpv, or in leaving with no mpv installed, is recorded too. The attempt is recorded too, not just the error: `TdStreamServer.start()` records the stream start (file, TDLib state) and `Player.play` records a swallowed double-press tap, so a log never again fails to say which video was tapped. Buffering before the first frame is recorded once, with a heartbeat in the event log every 10 s while it waits — a slow connection trickles bytes, so the 30 s read timeout never fires and no error is ever recorded; without the heartbeat a player that spins and is then closed leaves nothing. An end before the first frame, a local file that cannot play, and a player closing without ever playing are all recorded — the `onDestroy` net checks `!hasPlayed && !errorRecorded` (the old `errorSeen && !errorRecorded` net could never fire, since every error path records, so it is gone). The state transitions also go to the app's own event log (`last_events.txt`, a ring buffer, `EventLog`), printed in Send log as "App event log", because logcat on some devices returns no readable lines at all; `LogShare` says so explicitly instead of showing the unreadable dump. The server records what each request actually got, too (`TdStreamServer.handle`: first-byte latency and bytes served per request, and a line when headers went out with zero body bytes).
- **Search hides reposts.** "Search all channels" dedups by content (`LibraryRepository.dedupKey`: same folded title, length and size), not just by chat and message — the same video posted in two channels shows once, the newest copy; the phone screen also drops reposts across pages (`seenGlobal`). The grid adapter dedups by chat + message (`VideoCardAdapter.append`): message ids are per chat, so the same number in two chats is two videos.
- **The keep-alive service must go foreground first.** `StreamKeepAliveService.goForeground()` runs first in
  `onCreate`, before any other work, and a failure building the notification falls back to a bare one rather than skipping `startForeground()`: Android 12 kills the app when a service started with
  `startForegroundService()` does not call it within seconds, and on a slow TV that window is easy to miss.
  The service runs only while an external player has the screen, and it is started at tap time, before the
  player setup (`Player.play` for an external route, `PlayerActivity.handToMpv` for the decoder-failure
  hand-off) — never for the built-in player, which keeps the process in the foreground by itself. Starting
  it for every playback crashed the slow TV in 1.3.9: its `onCreate` waited on the main thread behind the
  player setup and missed the window. The service records reaching the foreground
  (`StreamKeepAliveService.isForeground`, in the event log), and each hand-off records that state when it
  launches an external player — a death with no foreground line after "opening in mpv" means the service
  never got there. While an external player has the screen (`Player.externalKind`), the launcher activity
  does not release the stream on resume: releasing it killed the stream mpv was playing (1.4.2: the
  loopback server answered 404 while the player was still buffering, because the resume had already
  released it). The release waits for mpv's result callback; VLC has no callback, so its return releases
  on resume.
- **One QR-code request at a time.** TDLib rejects a second authorization query while one is running ("Another authorization query has started"), so `Login.requestQrCode()` sends at most one request per wait-for-phone-number step and never while one is in flight (`qrRequestInFlight`, `qrRequested`). Re-entering that step — an error re-querying the authorization state — does not ask again; only an explicit tap retries. The link itself (and its refreshes) comes from TDLib as `AuthorizationStateWaitOtherDeviceConfirmation`; there is no timer.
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
  http://mpv-android.github.io/mpv-android/intent.html — VLC (`org.videolan.vlc`) is the second fallback for
  4K when mpv is not installed (mpv is not on Google Play for the TV, VLC is): it is started with
  `startActivity`, not launched for a result, because it reports no position when it closes, so the pending
  resume entry is left alone instead of being cleared as "gave up". The long-press menu offers mpv only when
  installed, but VLC always (`Player.externalPlayers`, mpv first, then VLC): VLC is on Google Play, so a tap
  without it installed opens its store page (`Player.vlcStoreIntent`, Play Store app or the web page) instead
  of playing; the manual VLC choice (`Player.play(useVlc = true)`) goes through the same `startActivity`
  path when VLC is installed. Both packages must be declared in the manifest `<queries>`: Android 11+
  hides undeclared packages, so `hasMpv`/`hasVlc` (`resolveActivity`) would always return false — 1.4.5:
  VLC was missing from `<queries>`, so the app reported VLC as not installed even when it was.

- **Updates stay verified.** An update is installed only when its SHA-256 matches the release's `.apk.sha256` and its
  signing certificate equals the installed app's. Don't loosen either check, and never commit the release key,
  `signing.properties` or anything from `dist/`. Releases are made with `scripts/release.sh` (see the README).

## Two apps

VueGram TV and VueGram (phone) are two installs from one codebase (Gradle product flavors, dimension `device`,
`appVersion` 1.4.5): the TV keeps applicationId `com.basoncao.vuegramtv`, the phone is `com.basoncao.vuegram`,
so each updates in place and a problem in one never ships in the other. Both are signed with the same release
key; each flavor's in-app updater only picks its own files from a release (`UPDATE_ASSET_PREFIX`: `vuegram-tv`
for the TV, `vuegram` for the phone; `Updates.chooseApk` takes the prefix, and `scripts/release.sh` publishes
six APKs, three per app). The app name each flavor calls itself is `APP_LABEL` (CrashLog and the log report
use it); the launcher label and the strings that name the app or the device come from the phone flavor's
resource overlays (`app/src/phone/res/values`, `values-vi`) — the TV uses the main strings.

- **Entry points.** `MainActivity` lives in `app/src/tv`, `PhoneMainActivity` in `app/src/phone`, and each
  flavor manifest declares only its own. The screens play through `MpvHost` (the activity's `playerLauncher`)
  instead of naming either activity, so the shared fragments compile in both flavors. `BackHandler`,
  `VoiceSearchHost` and `shouldDropSavedState` live in the main source set (`com.vuegram.app`); `AppRestart`
  restarts by the flavor's launcher class name (`BuildConfig.FLAVOR`), since the other activity is not
  compiled into this APK.
- **Shared.** Settings, Login, the TDLib engine, the player, VideoDownload and the log button stay shared.
  The exported downloads still go to one folder, Downloads/VueGram TV, in both apps. The phone flavor's
  strings are the only per-flavor resources besides its manifest and launcher.
- **Checking a change.** Flavors change the task names: `./gradlew testTvDebugUnitTest testPhoneDebugUnitTest
  lint assembleDebug` (plain `testDebugUnitTest`/`lintDebug` no longer exist; `assembleDebug` still builds
  both). CI needs the same change (see the workflow file) and its release artifact path becomes
  `app/build/outputs/apk/*/release/*.apk`, one artifact per flavor. `scripts/release.sh` builds both flavors
  and checks each APK against the release certificate.

## Send log

Settings › Send log (`LogShare`) saves the app log — header (app label, version, Android version, device model,
time), the saved crash report if any, the last stream failure and loopback probe (both kept on disk, so they
survive a restart), the app's own event log (`last_events.txt`: stream started, buffering and its heartbeat,
first frame, errors, silent closes — the timeline, printed even when logcat is unreadable), and this app's own
logcat (`logcat -d -v threadtime`, this app's UID, last 64 KB — no pid filter, since the lines around a failure
usually come from the previous process; a blank logcat says so instead of showing nothing, and a dump with no
readable lines says so instead of showing the raw unreadable dump) — and hands it to Android's share sheet, so a crash can be read without a
computer. Nothing is sent anywhere unless the viewer picks a destination. On a TV there is usually nothing to
share with, so the file is saved to Downloads/VueGram TV instead and the dialog says exactly where. The file
is shared through the FileProvider (`cache-path` `logs/` in `res/xml/file_paths.xml`).

## Phone UI

Two apps from one codebase (see above): the TV keeps `MainActivity` (Leanback launcher only) and its
remote-driven screens; the phone app opens `PhoneMainActivity` (the plain launcher). Never put TV focus or D-pad handling in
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
  of focus. The phone library skips the TV's folder tabs and per-channel rows: one list, pinned first. Typing in
  its search field narrows that list on the spot (folded by `Texts.fold`, so diacritics don't matter); Enter still
  opens "Search all channels". Android 15+ draws edge to edge, so `PhoneMainActivity` adds the system bars as
  padding on its root (`ViewCompat` insets listener, system bars only — the keyboard still resizes the window);
  without it the library's title sits under the status bar.
- **Downloads tab.** `DownloadedFiles` lists the exported videos from MediaStore (`Download/VueGram TV`, newest
  first); below Android 10 it lists the app's own Downloads folder and shares files through the `FileProvider`. Tap
  plays the copy in VueGram's own player (`PlayerActivity.intentForLocal`, by its content URI), long press deletes
  the exported file. On the TV the list is `TvDownloadsFragment`, opened from the **Downloads** button next to
  Settings on the library's top bar (same tap-to-play, hold-to-delete, and running-download note); on the phone it
  is the Downloads tab (`PhoneDownloadsFragment`). A video already downloaded also offers **Delete downloaded copy** in its own long-press menu
  (TV and phone alike). A download still running is not listed
  yet — its title and progress show in the note above the list (from `VideoDownload.current`, polled twice a second),
  and it appears when it finishes. A chat recreated mid-download re-attaches its progress dialog the same way the TV
  chat does (`reattachDownload`).
- **Prefer the downloaded copy (1.4.4).** A tap on a video already downloaded for offline viewing opens the
  exported copy instead of streaming, in the same player the route would have used (`Player.play` checks first):
  the built-in player opens it by its content URI (`intentForLocal`, as the Downloads screens do), and a 4K video
  or a manual mpv/VLC choice hands the local file to that player instead of the loopback stream URL (with a read
  grant for the content URI). No stream is started, and no resume point or history entry is recorded, as for a
  copy opened from Downloads. The match is the exported file's name (`VideoDownload.fileNameFor`: title +
  message id) with the size Telegram reported when it is known (`DownloadedFiles.isCompleteCopy`, kept pure with
  its unit test) — a download still running has no exported row yet, and a row still copying, empty, or of a
  different size never matches, so a tap then streams as before instead of opening the wrong file. The event log
  says which source a tap opened ("playing local copy" vs "stream started").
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

`./gradlew testTvDebugUnitTest testPhoneDebugUnitTest lint assembleDebug` must pass, as CI runs it (`.github/workflows/ci.yml`). Lint
stays at zero errors; `app/lint.xml` lists the few checks turned off, each with its reason. Unit tests are in
`app/src/test` (TdApi objects can be built in tests, but their `toString()` is native, so never print them). UI changes are checked on a real TV with screenshots (D-pad from every edge,
Back from each screen). Hebrew and English titles both occur: keep text `viewStart`-aligned and isolate mixed-language
strings with `BidiFormatter`.
