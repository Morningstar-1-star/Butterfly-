# Architecture and change map

Oriel is an Android client, not a hosted service. Start with [SCOPE.md](SCOPE.md),
[../PRIVACY.md](../PRIVACY.md) and [../CONTRIBUTING.md](../CONTRIBUTING.md).

## Ownership

| Area | Entry points | Tests |
| --- | --- | --- |
| YouTube pages, parsing and models | [YouTube.kt](../core/src/main/kotlin/app/oriel/core/YouTube.kt), [parsers](../core/src/main/kotlin/app/oriel/core/parse/), [models](../core/src/main/kotlin/app/oriel/core/model/) | [core tests](../core/src/test/kotlin/app/oriel/core/) |
| Stream resolution | [StreamResolver.kt](../core/src/main/kotlin/app/oriel/core/stream/StreamResolver.kt) | core stream tests; opt-in live playback tests |
| Dependency wiring and shared HTTP client | [AppGraph.kt](../app/src/main/java/app/oriel/AppGraph.kt) | [security tests](../app/src/test/java/app/oriel/security/), [CredentialGuardTest.kt](../core/src/test/kotlin/app/oriel/core/net/CredentialGuardTest.kt) |
| Playback and queue | [PlaybackService.kt](../app/src/main/java/app/oriel/playback/PlaybackService.kt), [PlayerConnection.kt](../app/src/main/java/app/oriel/playback/PlayerConnection.kt), [QueueController.kt](../app/src/main/java/app/oriel/playback/QueueController.kt) | [playback tests](../app/src/test/java/app/oriel/playback/) |
| UI and feed state | [OrielRoot.kt](../app/src/main/java/app/oriel/ui/OrielRoot.kt), [TabDeck.kt](../app/src/main/java/app/oriel/ui/TabDeck.kt) (the kept tab pages), [AppState.kt](../app/src/main/java/app/oriel/ui/AppState.kt), [FeedModel.kt](../app/src/main/java/app/oriel/ui/screens/FeedModel.kt) | [UI tests](../app/src/test/java/app/oriel/ui/) |
| Player sheet and watch page | [PlayerHost.kt](../app/src/main/java/app/oriel/ui/player/PlayerHost.kt) (sheet, floating window, gestures), [MiniBar.kt](../app/src/main/java/app/oriel/ui/player/MiniBar.kt) (the collapsed bar), [VideoPlayer.kt](../app/src/main/java/app/oriel/ui/player/VideoPlayer.kt) (controls and their gestures), [ControlBars.kt](../app/src/main/java/app/oriel/ui/player/ControlBars.kt) (their layout), [WatchContent.kt](../app/src/main/java/app/oriel/ui/player/WatchContent.kt), [WatchModel.kt](../app/src/main/java/app/oriel/ui/player/WatchModel.kt), [CommentsModel.kt](../app/src/main/java/app/oriel/ui/player/CommentsModel.kt) (shared with Shorts) | PlayerControlsTest, PlayerGestureTest, MiniPlayerTest, ScreenshotTest |
| Shared UI | [components](../app/src/main/java/app/oriel/ui/components/) (top bar in Chrome.kt, tab bar in FloatingTabBar.kt, sheets in Sheets.kt and their rows in SheetRows.kt, controls, video cards in FeedCards.kt and their rows in Mosaic.kt), [screens/Scaffold.kt](../app/src/main/java/app/oriel/ui/screens/Scaffold.kt) (page chrome), [theme](../app/src/main/java/app/oriel/ui/theme/), [glass](../app/src/main/java/app/oriel/ui/glass/) (`backdrop/` is vendored), [Adaptive.kt](../app/src/main/java/app/oriel/ui/Adaptive.kt) (tablet layout), [Routes.kt](../app/src/main/java/app/oriel/ui/navigation/Routes.kt) | screenshot tests in [UI tests](../app/src/test/java/app/oriel/ui/) |
| Media sources | [StreamDataSources.kt](../app/src/main/java/app/oriel/playback/StreamDataSources.kt), [AdaptiveSources.kt](../app/src/main/java/app/oriel/playback/AdaptiveSources.kt) (Auto's HLS ladder), [SabrDataSource.kt](../app/src/main/java/app/oriel/playback/SabrDataSource.kt), [Abr.kt](../app/src/main/java/app/oriel/playback/Abr.kt) (bandwidth, buffering), [RungSelection.kt](../app/src/main/java/app/oriel/playback/RungSelection.kt) (Auto's pick of a rung), [RungsMediaSource.kt](../app/src/main/java/app/oriel/playback/RungsMediaSource.kt) (the fixed-quality streams as a ladder), [Rescue.kt](../app/src/main/java/app/oriel/playback/Rescue.kt), [WatchReporter.kt](../app/src/main/java/app/oriel/playback/WatchReporter.kt) (history pings) | [playback tests](../app/src/test/java/app/oriel/playback/); shaped networks in [lab](../app/src/test/java/app/oriel/playback/lab/) |
| Persistence and account storage | [data](../app/src/main/java/app/oriel/data/) (notification choices in NotificationRules.kt), [Stored.kt](../app/src/main/java/app/oriel/util/Stored.kt), [AtomicJson.kt](../app/src/main/java/app/oriel/util/AtomicJson.kt) | [data tests](../app/src/test/java/app/oriel/data/), [invented storage fixtures](../app/src/test/resources/stored/) |
| Diagnostics | [CrashLog.kt](../app/src/main/java/app/oriel/util/CrashLog.kt), [Scrubber.kt](../app/src/main/java/app/oriel/util/Scrubber.kt), [ProblemReport.kt](../app/src/main/java/app/oriel/util/ProblemReport.kt) | [util tests](../app/src/test/java/app/oriel/util/) |
| Verified app updates | [update](../app/src/main/java/app/oriel/update/) | [update tests](../app/src/test/java/app/oriel/update/) |

## Data flow and boundaries

Compose screens consume app state and feed models. `AppGraph` wires the API client, stores,
network monitoring and diagnostics. `core` owns API access, parsing and stream resolution;
it is a JVM module and must not depend on Android UI, Context or app classes. `app` depends
on `core`, owns Android storage, and supplies the playback service and Media3 data sources.
`PlayerConnection` connects UI controls to the media session; avoid making a second player
in a screen. Check existing state owners before adding another cache or coroutine scope.

Accounts are profiles (`data/ProfileStore.kt`): the Guest and each account signed in here, each
with its own directory under `files/profiles/`, sealed cookie and visitor ID. `AccountManager`
owns which one is in use and switches between them; `graph.library` is an `ActiveLibrary` that
follows the switch. Work that outlives a frame (syncs, mirrors to YouTube, watch-time reports)
captures `AccountManager.epoch` when it starts and drops its result once the epoch has moved, so
nothing of one account is written to, or sent as, another.

Parsed page caching lives in `core`'s `PageCache`; disk pages live in `data/PageDiskCache.kt`.
Every page request goes through `core`'s `net/Link.kt`, which asks again on a spare connection when
one goes silent and measures how soon YouTube answers; waits meant for a fast line stretch with that
(`Link.patient`). `data/Connection.kt` is the only thing that retries while YouTube can't be reached;
anything that failed (a page, a picture, a video in either player) waits on it. Fetching ahead of the
reader (`data/Ahead.kt`, `PlayerConnection.warmAhead`) happens only while it says there's room.
The opening of a video likely to be tapped is loaded by `playback/ReadyVideos.kt`, in the main player's own
pipeline; the Shorts player is made ahead by `ui/screens/ShortsStandby.kt`.
Playback byte caches live in `playback/MediaCaches.kt` and stay private.

For on-demand playback, `Throughput` times reads while a transfer is in progress. `RungSelection`
accounts for request latency, playback speed and bytes already received before changing height.
With less than five seconds of playout buffered, a higher rung must fit a whole segment into
the available time. A partially loaded segment can get up to three extra seconds during a dip
while a complete lower-quality replacement still fits. With under five seconds left, Auto
also checks the rate between the first and latest bytes of the current segment. Once
those samples span 600 ms, Auto can switch during a pause using the rate up to the last
byte. A gap of at least a second resets that measurement when bytes resume. A dead
socket still resumes a partial transfer at the same byte. If HLS requires the same segment again
at the same quality, the player lets the retry proceed.
Video reads are tracked per period, including across buffered seeks and playlist transitions,
so audio cannot hide a stuck segment. Media3 can
resume a partial transfer at the next byte. Recent fast reads can shorten the 5 s timeout to
1.2 s on a low-latency link. A timeout restores the full allowance for retries. Live HLS uses
the normal 8 s client and Media3's live selection rules.

A manual pick sets a target. The player can drop below it to avoid a stall and climb back
when delivery recovers. On demand, `CeilingTrackSelector` keeps the supported track set stable
and applies size limits to future segments. Changing the target within the same HLS or indexed
file ladder keeps queued samples. Explicit SABR and manual picks with high audio quality use
the file resolver to preserve those preferences.

On both video paths, `Opening` measures how fast the playable buffer grows at the chosen speed.
At twice the rate playback needs, 0.6 seconds of playout can be enough to start. A shorter
playout time per segment also allows a one-second start with a smaller margin. Above 1×,
Auto budgets a whole opening segment against an unverified estimate. On an unmeasured
or marginal line it aims to finish that segment before playback enters it, with a 2.75 s
limit from the first buffered samples. At 2× and above,
manual HLS aims for 2.5 seconds of playout unless the bandwidth budget covers three times
demand. A switch can require loading the preceding segment at the new quality as well. After
1.1 seconds of buffer growth the normal 1.5-second threshold is enough. After a sudden
drop or a lower ceiling, `QuickStart` briefly limits loading ahead at reduced quality to seven
seconds of playout. Two fast transfers can restore the bandwidth estimate before small
segments fill the rest of the video at low quality.

Above the HLS ladder or without one, `RungsMediaSource` switches between indexed files at aligned
segment boundaries. Each height needs its own resolve. A hardware decoder must support the new format
to switch to H.264 or climb to VP9 or AV1. Other codec changes require a new source.
On unmetered connections without Data Saver, `WarmRungs` can prepare a smaller file alongside
the opening index. Under those conditions, Auto above 1× can open an unresolved file
at 480p on an unmeasured connection. Audio shares the opening resolve. Auto aims for
at least two complete segments covering 5.5 seconds of playout before starting, subject
to the same time limit. At 2× that takes three five-second segments. The original
ceiling stays in the queue. If the ceiling is still unresolved, a restart can reuse the
cached 480p opening. While a higher file resolves, loading ahead can pause for up to
ten seconds once both the opening target and 5.5 seconds of playout are covered. A stall disables
this pause for ten seconds to allow a refill. A pending file is reconsidered
every 250 ms during a cancellable transfer.
On metered connections and with Data Saver, a measured shortfall can
still trigger preparation of a suitable file. While buffering, delivery below half the required
rate can start that resolve after half a second of samples. `Rescue` can request a lower file even after
a previous video established a fast bandwidth estimate. On marginal connections,
`Opening` allows up to three extra seconds for the segment or the smaller stream to arrive.
While a completed segment covers the playhead, the selector can replace the next segment
without losing the first. For a slow segment already being played, `Rescue` can restart at
the same position once a lower height is ready. After playback starts, gaps shorter than
1.5 seconds preserve the buffer samples. During a stall, the active video transfer can
lower the estimate used for the restart. A lower-quality restart uses the normal start
threshold while the estimate is uncertain. SABR and unindexed files require a restart to step down.
After a stall, `Refill` relaxes the wait to two seconds of playout when the buffer
grows at least 25% faster than playback for two consecutive 700 ms samples.
Measure any change to these with the playback lab ([QA.md](QA.md#playback-lab)). Persisted user data
has migration rules in CONTRIBUTING; disposable cached pages use a cache version instead.

Network credentials must stay behind the credential guard. Diagnostics pass through the
existing scrubber before writing; do not add raw HTTP logging to debug a failure. Crash reports
stay local unless the user shares them. Read PRIVACY before changing any outbound reporting.

## Terms

- **Ladder, rung:** the HLS variants YouTube offers for a video, and one of them. Auto quality plays the ladder.
- **SABR:** YouTube's server-driven streaming protocol, the alternative to classic googlevideo URLs.
- **Warm-up:** the first seconds in which a freshly issued stream URL answers 403.
- **Liquid glass, liquid motion:** the backdrop-sampling material in `ui/glass`, and the stretch-and-settle
  animation in `ui/theme/Liquid.kt`. Each has its own setting.
- **The mock:** [design/liquid/index.html](../design/liquid/index.html), which the liquid motion code follows.

## Choosing verification

Use invented parser fixtures for response-shape changes, storage migration fixtures for persisted
models, coroutine tests for feed/cache races, and Robolectric UI tests for navigation and gestures.
UI work follows [DESIGN.md](DESIGN.md). Live tests require explicit opt-in and network access;
offline tests and fake decoders cannot prove device playback, audio, rendering or thermal behavior.
Use the [targeted commands](QA.md#targeted-feedback) during iteration.

Run `scripts/verify.sh` before handoff. Test HTML reports are under each module's
`build/reports/tests/`; lint reports are under `app/build/reports/`, and recorded screenshots
under `app/build/screenshots/`. CI uploads reports even when verification fails.
