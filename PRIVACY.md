# Privacy

Oriel has no server and no account of its own. This page lists everything it stores and
everything it sends, and to whom.

## Stored on your phone

- Watch history, search history, resume positions, likes, saved and local playlists, followed
  channels and settings. They stay in the app's private storage and are excluded from
  Android backups and device-to-device transfers. Pausing or clearing history is in
  Settings › Privacy & storage.
- If you sign in: your YouTube session cookie, in the app's private storage, encrypted
  (AES-256-GCM) with a key that stays in the Android Keystore and can't be exported. It's never
  logged, and it never leaves the phone except to YouTube's and Google's own servers.
- With several accounts (You › Accounts), each account and the Guest keep their own library
  (everything in the first item but settings, which are shared), and each account its own
  encrypted cookie. Only the account in use sends
  requests, with its own cookie and its own visitor ID; the others send nothing. Accounts on the
  same phone still share its network address, so YouTube may be able to tell they're used on one
  device. Removing an account deletes its library and cookie from the phone; signing out deletes
  the cookie and keeps the library for when you sign in again. Neither changes anything on YouTube.
- Problem reports: the last five crashes and the last forty errors (playback errors and failed
  page loads), in the app's private storage, until newer ones replace them or you clear them in
  Settings › About › Report a problem. URL queries, cookies, auth headers, email addresses and
  long tokens are removed before they're written. They leave the phone only if you send a report
  yourself, as a GitHub issue you submit in your browser or through the share sheet, and you see
  the full text first.

- Which notifications you've asked to see, and which channels you've muted, for each account.
  Oriel doesn't send these to YouTube.
- Caches, which Settings › Privacy & storage › Clear caches empties: thumbnails, pages you've
  opened, and the data of videos you played (up to 1 GB unless you change it; never files you
  can open). Also the queue you were playing, how fast your connection measured, and an update you
  downloaded.

## Sent to YouTube (Google)

Oriel talks to YouTube the way its website does: to load feeds, search and play videos,
and, if you sign in, to read and update your account (likes, subscriptions, playlists, watch
history, and the comments you post, change or delete, which are public). The hosts are youtube.com, googlevideo.com (video), ytimg.com, ggpht.com and
googleusercontent.com (images), and accounts.google.com when you sign in. Signed out, YouTube
gives the app a visitor ID, as it gives a browser, and Oriel sends it back with later requests.
It also asks youtube.com and ytimg.com for an empty page, without your cookie, to see whether the
connection works. Voice search is done by your phone's speech recogniser; Oriel receives only the words.
Google's [privacy policy](https://policies.google.com/privacy) applies to all of it.

## Sent to community services (each can be turned off in Settings)

- **SponsorBlock** (sponsor.ajay.app): the first four characters of a hash of the ID of the video
  you open, never the ID itself, and the kinds of segment you've chosen to skip. The server answers with the segments of every video whose hash
  starts the same way, and the app picks out the one it's playing.
- **Return YouTube Dislike** (returnyoutubedislikeapi.com): the ID of the video you open, to fetch
  its dislike count.

These services see your IP address, as any server you connect to does.

## Update checks (can be turned off in Settings)

Official builds look for a newer version of Oriel once a day when the app starts, and when you
tap Settings › This phone › Check for updates. Any build may also look when you open What's new,
to show the notes. They ask GitHub's API (api.github.com) for the list
of Oriel's releases; if you choose to update, the app's file and its checksums are fetched from
GitHub's download hosts (github.com and githubusercontent.com). These are ordinary
requests with no cookies, no account and no identifiers: the only thing they carry about you is
the app's version, in the User-Agent (`Oriel/1.0.0`). GitHub sees your IP address, as any server
does. Turn off Settings › This phone › Check once a day to stop the daily check. Builds made from
source in debug mode never check for updates.

## Anonymous usage counts (opt-in)

Official releases ask once, on first launch, whether you'd like to share anonymous usage counts.
They're off unless you say yes, and you can change your answer in Settings › Privacy & storage.
Builds made from source without an analytics key never ask and never send anything.

If you opt in, the app sends these events to [Aptabase](https://aptabase.com), an open-source
analytics service that doesn't store IP addresses or use device identifiers:

| Event | Extra details |
|---|---|
| App opened | whether you're signed in, and whether it's the first time the app was opened |
| Video played | whether it was a Short, part of a queue, or shuffled |
| Shorts opened | none |
| Search made | whether it was by voice |
| Crash | sent on the next launch after a crash: whether it was a crash, a freeze (ANR) or a native crash, and the exception's class name (like `IllegalStateException`) |

Each event also carries the app version and build number, Android version, device model, language
and region, and a random session ID that changes after an hour without use.

It **never** includes what you watch or search for, video or channel IDs, your account,
stack traces, error messages or problem reports, or anything else that could identify you.

## Contact

Questions or requests: open an issue on the project's GitHub repository.
