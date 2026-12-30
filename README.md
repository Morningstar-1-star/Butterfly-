<p align="center"><img src="assets/hero.webp" alt="Oriel: a fluid, open-source YouTube client for Android. Three phones show a video page, Home and a Short."></p>

# Oriel

A YouTube client for Android with a liquid glass interface. Pages grow out of what you tap and follow your finger, cards take their colour from their pictures, and videos and Shorts load ahead so they open quickly. It's for watching videos, not music, and it works signed out: signing in is optional and brings in your own home feed, subscriptions, playlists, likes and history.

**[Get the latest release](https://github.com/khush2003/oriel/releases/latest)** · Android 8 or newer · Free, GPL-3.0, no ads

Oriel is an independent project made by [khush2003](https://github.com/khush2003). It is not affiliated with, endorsed by or connected to YouTube or Google.

<p align="center"><img src="assets/screens.webp" alt="Following, comments over a video, the You page in light mode, and Appearance settings"></p>

<sub>Rendered from Oriel's own interface code. The videos, channels, comments and pictures are invented.</sub>

https://github.com/user-attachments/assets/d00ba5c1-be41-46a1-a014-58ee14e59791

## Install

1. On your phone, open the [latest release](https://github.com/khush2003/oriel/releases/latest) and download `Oriel-…-arm64-v8a.apk`. If it won't install, use the `universal` one.
2. Open the file, and allow your browser to install apps if Android asks.

Oriel offers newer versions itself. [Obtainium](https://github.com/ImranR98/Obtainium) works too: add `https://github.com/khush2003/oriel`. To check a download first, see [Checking a release](docs/RELEASING.md#checking-a-release).

## Features

- **Player.** One video surface moves between the watch page, fullscreen and a floating picture-in-picture window, following the finger. In fullscreen, swipe up for what's next, drag sideways to seek and, if you like, swipe the sides for brightness and volume. Double-tap to seek; hold to play faster, slide to choose how fast and up to keep it; and scrub with frame previews, finer the further your finger is from the bar, with chapters and SponsorBlock segments.
- **Background play.** Tap the headphones button in picture-in-picture to close the floating window and keep listening. Sound carries on with the screen off, with controls in the notification, over Bluetooth and in Android Auto.
- **Quality.** 144p to 2160p, set per network, with a data saver. Auto adapts to your connection and playback speed. If you choose a resolution, Oriel can temporarily lower it to keep the video playing. Audio tracks (original language preferred), captions with auto-translate and a style of your own, speed, loop and a sleep timer.
- **No ad breaks.**
- **Watch page.** Description, chapters you can tap, a transcript to search and jump around by, live chat to read, comments with replies and sorting (signed in, you can write, edit and delete your own), the playlist panel, related videos and Autoplay.
- **Shorts.** A vertical pager with comments, sounds and scrubbing.
- **Search.** Suggestions, recent searches, voice, and all of YouTube's filters.
- **Home and Following.** YouTube's own feeds when signed in, and feeds that work signed out. Videos you've watched stay out of them.
- **Channels and playlists.** Channel tabs, sorting and About; playlists you can play, shuffle and save; local playlists you can rename and reorder.
- **Library.** History you can search and pause, Watch later, likes, playlists and a notifications inbox. Changes work offline; signed in, they're mirrored to your account, and what you watch reaches your YouTube history.
- **Accounts.** A Guest and several signed-in accounts, each with its own library.
- **Phones and tablets.**
- **Community extras.** SponsorBlock and Return YouTube Dislike; both can be turned off.
- **Appearance.** Light, dark and true black, with seven accent colours. Liquid glass and liquid motion each have a switch, as do Reduce motion and Solid surfaces.

## What it doesn't do

- Downloads, Premium unlocking and getting around YouTube's bot checks or region locks: never ([`docs/SCOPE.md`](docs/SCOPE.md)).
- Casting, push notifications, writing in live chat, chat replays, uploading: not supported.
- Google can block sign-in inside apps at any time; Oriel works signed out.

## Building

Oriel is written in Kotlin with Jetpack Compose and Media3. JDK 17 runs Gradle, with Android SDK platform 37.1. Tests also need JDK 21, which Gradle downloads.

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/
./gradlew :app:assembleDev       # the release's optimised code under the debug package: judge smoothness on this
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/, one APK per ABI and a universal one
scripts/verify.sh                # guardrails, tests, lint and a debug build, as CI runs them
```

Release APKs are unsigned without your own key; see [the signing guide](docs/RELEASING.md#signing). Setup, single tests, live tests and the phone checklist are in [`docs/QA.md`](docs/QA.md); the code map is [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Privacy

Oriel has no server. What it stores on the phone and what it sends to YouTube, SponsorBlock, Return YouTube Dislike and GitHub is listed in [`PRIVACY.md`](PRIVACY.md).

## Contributing

Start with [`CONTRIBUTING.md`](CONTRIBUTING.md), then [`docs/SCOPE.md`](docs/SCOPE.md) and [`docs/DESIGN.md`](docs/DESIGN.md). AI-assisted work follows [`AGENTS.md`](AGENTS.md). Plans are in [`docs/ROADMAP.md`](docs/ROADMAP.md), and security problems go through [`SECURITY.md`](SECURITY.md).

## Licence

Oriel © 2026 [khush2003](https://github.com/khush2003). It's free software under the GNU GPL v3.0 only (`LICENSE`), with additional attribution terms under the GPL's section 7 (`NOTICE`). In short, you can use, study, change and share Oriel, including commercially, as long as you keep the source open under the same terms, keep the credit to khush2003 (in the app's About screen and in your README or store listing), and give a modified version its own name, icon and app ID. The name and logo aren't covered by the licence; see `TRADEMARKS.md`.

Oriel uses InnerTubeX (GPL-3.0), and adapts code and design from [BitChord](https://github.com/kushagrasinghx/BitChord) (GPL-3.0); those parts stay under their authors' terms. The liquid-glass backdrop is Kyant's library (Apache-2.0), and those files keep its header. `THIRD_PARTY.md` lists every source, library, font and data set with its licence; licence texts are in `LICENSES/`.

YouTube's Terms of Service don't permit access through unofficial clients. Oriel talks to the same internal APIs as YouTube's own apps and website, and it doesn't show ads. Use it at your own risk: an account you sign in with could be restricted.
