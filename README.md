# Butterfly

A fast, lightweight, liquid-glass Android video client built by **[Morningstar-1-star](https://github.com/Morningstar-1-star)** — combining a fluid YouTube experience (with optional Google sign-in and fast-start HLS playback) with curated native extractors and optional **[Butterfly-MediaServer](https://github.com/Morningstar-1-star/Butterfly-MediaServer)** integration.

**[Download Latest APK](https://github.com/Morningstar-1-star/Butterfly-/releases/latest)** · Android 8.0+ (`arm64-v8a`) · GPL-3.0 · No ads

---

## Highlights

- **Ultra-slim ~7 MB APK** — native Kotlin extractors only; heavy Python/`yt-dlp-android`, Sherpa-ONNX, and ML Kit native libraries were moved out so Butterfly stays small, cold-starts fast, and delegates `yt-dlp` fallback to the always-latest binary on `Butterfly-MediaServer`.
- **Clean Liquid Glass UI** — tuned transparency and lighter blur for sharper readability in dark, true black, and light themes.
- **Fast-start YouTube playback** — VisionOS-first client selection, tuned ABR startup buffers, and startup HLS playlist reordering.
- **Home feed mixing** — pin any enabled source inside **Sources** to interleave its videos directly into the YouTube Home feed, complete with source badges on each thumbnail.
- **Auto-hiding topic bar** — swipe down / scroll down to hide the top chip bar (and bring it right back on scroll up), with the **Sources** button placed right in front of the tags.
- **Morphe-inspired player extras**
  - **NicoNico scrolling comments** overlay (toggleable, fed from real video comments)
  - **Top-left Watch Later & Queue quick actions** on feed card thumbnails
  - **Filter tags** inside **Watch Later** and **Playlists**
  - **1-tap Loop video button** right on the player bar
  - **Custom seekbar colour & custom thumb image picker**
  - **Fullscreen swipe gestures**: left side = brightness, right side = volume, top band = playback speed (`0.25x–3.0x`)
- **Built-in DNS-over-HTTPS (DoH) fallback** — connects cleanly to `Butterfly-MediaServer`, OlaMovies, and image/stream CDNs even when system DNS sinkholes domains to `0.0.0.0` / `::`.
- **Strict cookie isolation** — all non-YouTube sources, MediaServer calls, and external media playback use a cookie-free client. Google/YouTube cookies never leave YouTube hosts.

---

## Integrated Sources

| Category | Providers |
|---|---|
| **YouTube** | Full InnerTube feed, Shorts, Watch Later, Playlists, History, Comments, optional Google Sign-In |
| **General (5)** | Dailymotion · Bilibili · OlaMovies (`v8.olamovies.mov`) · Tencent Video (`v.qq.com`) · Archive.org |
| **18+ & Hentai (9, opt-in toggle)** | Sextb · Pornhub · Eporner · xHamster · NoodleMagazine · SpankBang · Beeg · Rule34 · Hstream (`hstream.moe`) |
| **Server-side (`Butterfly-MediaServer`)** | Always-latest `yt-dlp` extraction + plugin support, TMDB trending/search, optional provider routes |

---

## Building

Requires JDK 17 (Gradle) and Android SDK platform 37.1 (`arm64-v8a` split):

```sh
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

---

## Credits & Licence

Butterfly is free software under the **GNU GPL v3.0** (`LICENSE`), with additional attribution terms under GPL section 7 (`NOTICE`).

- Built on top of **[Oriel](https://github.com/khush2003/oriel)** by **[khush2003](https://github.com/khush2003)** (GPL-3.0).
- Fast-start HLS startup optimization adapted from **[Litube](https://github.com/HydeYYHH/Litube)** (GPL-3.0).
- Uses **InnerTubeX** (GPL-3.0), adapts interface patterns from **[BitChord](https://github.com/kushagrasinghx/BitChord)** (GPL-3.0), and renders liquid glass using **Kyant0/backdrop** (Apache-2.0). Full third-party list: `THIRD_PARTY.md`.
- Feature ideas inspired by **[MorpheApp/morphe-patches](https://github.com/MorpheApp/morphe-patches)**.

YouTube's Terms of Service do not permit access via unofficial clients; use Butterfly at your own risk. Butterfly is not affiliated with or endorsed by YouTube or Google.
