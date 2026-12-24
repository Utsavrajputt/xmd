# XMD Feature Plans

Ten candidate features for XMD. Nothing here is started.

**Read this first**

- Class names (`DownloadEngine`, `LinkRefetchActivity`, `MediaSniffer`, `share/`) come from earlier XMD work. These plans have **not** been checked against the current code.
- Session counts, APK size figures and usefulness ratings are estimates, not measurements.
- A "session" is one focused build round: code, CI build, test on phone, fixes.

## Overview

| # | Plan | Everyday use | Wow | Sessions | Extra APK size |
|---|------|--------------|-----|----------|----------------|
| 1 | X-Ray (take only what you need) | Medium | High | 6-8 | < 0.5 MB |
| 2 | Teach Mode (site autopilot) | Low-Medium | High | 9-11 | < 0.5 MB |
| 3 | Instant Play (watch while downloading) | High | High | 4-5 | < 0.2 MB |
| 4 | Network Bonding (Wi-Fi + mobile) | High on slow Wi-Fi | High | 3-4 | < 0.1 MB |
| 5 | Leftover Data (use unused daily quota) | High on daily-cap plans | Medium-High | 3-4 | < 0.1 MB |
| 6 | Remote Control + Automation API | Medium | Medium | 3-4 | < 0.2 MB |
| 7 | Subscriptions (auto-download new items) | Medium-High | Medium | 4-5 | < 0.3 MB |
| 8 | Search Inside Videos | Low-Medium | High | 6-8 | Several MB + models |
| 9 | Smart Library | Medium-High | Low-Medium | 3-4 | < 0.2 MB |
| 10 | Phone Swarm | Low | High | 7-10 | < 0.2 MB |

**Suggested order:** 3, 5, 4, 1. These give the most daily value for the effort.

## Shared groundwork (1 session, do before 1, 3, 4 or 10)

Make `DownloadEngine` able to:

- Fetch any byte range on request, not only fixed segments.
- Change segment priority while a download is running.
- Report which byte ranges are already on disk.
- Use a chosen source (URL, headers, network) per segment.
- Check range support with `Range: bytes=0-0` and expect HTTP 206. Do not trust `Accept-Ranges` alone.

Plans 1, 3, 4, 10 and the multi-server part of 2 all depend on this.

## Android limits that affect several plans

- On Android 15+ (apps targeting it), `dataSync` foreground services get 6 hours in 24. Bringing the app to the foreground resets the timer. Handle `Service.onTimeout`.
- User-initiated data transfer jobs (Android 14+) suit long downloads, but must be scheduled while the app is visible.
- Before shipping any LAN feature (3, 6, 10), check the local network permission rules for your `targetSdk`.

---

## 1. X-Ray: take only what you need

**What:** Look inside a remote file before downloading it, download only the part you want, and update a file by fetching only what changed.

**Why:** No special server is needed, only range support.

**How you use it**

1. Long-press a link or tap "X-Ray" in the Add Download dialog.
2. See contents: ZIP file list, APK details, or video frames.
3. Tick files or drag a clip range.
4. Download just that.

**Design**

- `RemoteSource`: reads byte ranges with a small block cache.
- `RemoteZip`: finds the end-of-central-directory record in the last ~64 KB, supports ZIP64, lists entries.
- Extraction: read the local header first (its length can differ from the central one), then stored or deflate (`Inflater(true)`), then verify CRC32.
- APK view: parse binary `AndroidManifest.xml` for package, version and permissions. Read signer certificates from the APK Signing Block. Compare with the installed app. This shows the signer; it does not verify the signature.
- Video view: `MediaDataSource` over ranges, `MediaMetadataRetriever` for frames.
- Clip: `MediaExtractor` + `MediaMuxer`, no re-encoding, cuts on keyframes. MP4 first.
- **Smart Update:** match old and new entries by name, CRC32, both sizes and method. Copy matching compressed bytes from the old file, fetch everything else, then verify.
  - For an installed app, the old APK can be read from `applicationInfo.sourceDir`, so no saved copy is needed. This fits XMD self-update.
  - Verify with the SHA-256 digest GitHub publishes for release assets.
  - With no digest: allow it for APKs only (Android rejects a broken signature at install), and fall back to a full download on failure.

**Edge cases**

- Entry names with `../` must be rejected (zip-slip).
- Encrypted ZIP entries: not supported in v1.
- File changes on the server mid-read: check ETag or Last-Modified.
- Server ignores ranges: offer a normal download.
- Reading other apps' versions can need package visibility permission.
- Split APKs: base APK only in v1.

**Catches:** ZIP-family files only (ZIP, APK, JAR, CBZ). No RAR or tar.gz.

**Sessions:** 1) ZIP reader, 2) browse UI, 3) extract selected, 4) APK view, 5-6) Smart Update, 7) frames and clip, 8) polish.

**Done when:** one file from a multi-GB ZIP downloads with only a few extra KB of overhead, and a Smart Update of XMD matches the published SHA-256.

---

## 2. Teach Mode: site autopilot

**Status:** specified in detail, then set aside as not useful enough for now.

**What:** Tap through a download site once. XMD records the steps and replays them.

**Decided**

- Uses: revive expired links, grab all episodes, run on similar pages, watch for new episodes.
- Recording: a Teach button, plus "Save these steps?" after a browser download.
- Episodes: tap two examples, XMD finds the rest, you tick checkboxes.
- Replay is visible, with a tap ripple and a step card.
- Pop-ups, redirects and timers are handled automatically, and ads are blocked.
- A failed step pauses; you tap it and the recipe updates itself.
- Quality: your choice, else the next best.
- Servers: fastest among those on that page. No searching other websites.
- New episodes: daily check on Wi-Fi, then a notification; you tap to run.
- Sharing: file and QR. Recipes are locked to one site, never store typed text or passwords, and are reviewed before first run.

**Proposed defaults (not confirmed)**

- Captchas always pause for you.
- Unsaved taps stay in memory only.
- Ad blocking can be turned off per recipe. The filter list downloads on first use.
- Server speed: start at once on the best known server, test others in the background, and switch or use several only if they serve the identical file.

**Design**

- `RecipeRecorder`: injected script captures taps and saves several selectors per target (data attributes, id, text, CSS path). Pass messages with `addWebMessageListener` and origin rules, not an open JavaScript interface.
- `RecipePlayer`: finds the target, scrolls to it, sends a real touch event at its position.
- Capture: reuse `LinkRefetchActivity`, the download listener and `MediaSniffer`.
- Tables: `Recipe`, `RecipeStep`, `ServerStat`, `SeenEpisode` (next DB version).
- Checks: WorkManager with an unmetered-network constraint. Light HTTP fetch first; a hidden WebView only if the list needs JavaScript (less reliable).
- Recipe file: versioned JSON. For QR, compress it; fall back to a file if too large.

**Edge cases**

- Site redesign: selectors fail, so ask you to tap.
- Cross-origin iframes are hard; v1 pauses for you.
- Off-site redirects are blocked unless the recipe expects them.
- Login expired: pause, never auto-fill.
- Duplicate episodes are skipped.
- Server files that differ in size are never merged.

**Catches:** only helps on multi-step sites. Recipes need upkeep.

**Sessions:** 1-2) record and replay, 3) link revival, 4-5) self-repair, pop-ups, ads, 6-7) episodes and similar pages, 8-9) checks and sharing, 10-11) multi-server speed.

**Done when:** replay works reliably on at least 2 of 3 sites you actually use. Test this after session 2 and stop if it fails.

---

## 3. Instant Play: watch while downloading

**What:** Play a video before it finishes, skip ahead, and optionally watch on a laptop or TV.

**Why:** Useful on the first video you download.

**How you use it:** tap "Play" on an active download. It opens in your player. Skipping ahead makes XMD fetch that part first.

**Design**

- `PlaybackServer`: local HTTP server (reuse Ktor CIO from `share/`) on `127.0.0.1` with a random token in the URL, supporting range requests.
- A request for missing bytes raises that range's priority and waits until it arrives.
- Start with external players (VLC, MX Player): no size cost. An in-app player can come later (adds roughly 1-2 MB).
- LAN viewing goes through the existing Transfer server and its password.
- Torrents: libtorrent piece deadlines.
- HLS: serve a local playlist that grows as segments finish.

**Edge cases**

- MP4 with its index at the end: fetch the tail first. MKV seek data may also be at the end.
- No range support: play only what has downloaded, no skipping ahead.
- Player closes: restore normal priority.
- Download fails or link expires mid-play: show the error, keep the partial file.
- Browsers cannot play every format, so laptop or TV viewing works best with MP4.

**Catches:** YouTube downloads with separate video and audio are not in v1.

**Sessions:** 1) server, 2) priority on seek, 3) UI and players, 4) torrents, 5) HLS and LAN.

**Done when:** a large MP4 starts within seconds and seeking to 80% plays without finishing the file.

---

## 4. Network Bonding: Wi-Fi and mobile together

**What:** Download one file over both connections at once.

**Why:** Faster when neither connection is fast enough alone. The gain depends on both networks and the server.

**How you use it:** turn on "Boost" for a download. A two-colour graph shows each connection.

**Design**

- `ConnectivityManager.requestNetwork` for cellular (needs `CHANGE_NETWORK_STATE`).
- One HTTP client per network, using `network.socketFactory` and DNS lookups on that network. Keep this consistent with XMD's Private DNS setting.
- Segments come from a shared queue, so the faster network takes more.
- Release the cellular request when done.

**Safety**

- Off by default. Mobile data limit per download and per day.
- Only for files above a size you set.
- Show mobile data used.

**Edge cases**

- Link tied to one IP (403 on the second network): stop bonding for that site and remember it.
- Different file from a different CDN edge: compare size and ETag.
- One network drops: its segments return to the queue.
- Battery saver or data saver on: pause bonding.

**Catches:** uses mobile data. Some phones already offer a similar system feature. Torrents are not in v1.

**Sessions:** 1) network binding, 2) scheduler, 3) limits and graph, 4) edge cases.

**Done when:** combined speed is clearly higher than Wi-Fi alone on a test file, and the data limit stops mobile use exactly.

---

## 5. Leftover Data: use your unused daily quota

**What:** XMD runs queued downloads late in the day using mobile data you would otherwise lose, and stops before the cap.

**Why:** Turns expiring data into finished downloads with no effort.

**How you use it:** set your daily cap and reset time once. Mark downloads "use leftover data".

**Design**

- Read usage with `NetworkStatsManager` (needs the Usage access permission).
- Planner: remaining = cap - used - safety reserve. Pick queued items that fit, pause at the limit, resume another day.
- Trigger: an exact alarm that starts the download service in the last hours before reset.

**Edge cases**

- Carrier and phone counts differ: keep a reserve (default 100 MB).
- Reset time passes mid-download: stop and recount.
- Link expired overnight: refresh it with the existing refetch flow.
- Hotspot use counts against the same quota.
- Permission denied: fall back to a manual "download up to X MB" limit.
- Phone off or battery low: skip that night.

**Sessions:** 1) usage reading, 2) planner, 3) scheduling, 4) UI and testing.

**Done when:** a week of runs never exceeds the cap.

---

## 6. Remote Control + Automation API

**What:** Add and manage downloads from a laptop browser, Termux or automation apps.

**Why:** Paste a link on a laptop and it downloads on the phone.

**Design**

- Extend the Transfer server: `GET /api/queue`, `POST /api/add`, pause, resume, delete.
- Web page with live progress.
- Android intent for Termux and Tasker. `ShareReceiverActivity` already accepts `ACTION_SEND`, so this can start there:
  `am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "URL" -n <your.package>/<receiver class>`

**Security**

- Off by default, token required.
- Check `Host` and `Origin` so random web pages cannot call the local server.
- No silent downloads from other apps without the token.
- Never expose file paths or cookies.

**Edge cases:** IP changes, port in use, service stopped by the system, duplicate adds.

**Sessions:** 1) API, 2) web UI, 3) intents and token, 4) hardening.

**Done when:** a link sent from a laptop appears in the queue with live progress.

---

## 7. Subscriptions: new items download themselves

**What:** Follow YouTube channels and playlists, RSS or torrent feeds, and GitHub releases.

**Why:** No manual checking. GitHub release tracking appeals to developers.

**Design**

- `Subscription` and `SeenItem` tables.
- YouTube: use the channel or playlist RSS feed for light checks, yt-dlp to download.
- Feeds: RSS/Atom, including magnet links.
- GitHub: releases API, asset name filter, pairs with Smart Update.
- WorkManager checks. Per subscription: keywords, quality, notify or auto-download, keep last N.

**Edge cases**

- First sync marks existing items as seen.
- Feeds list only recent items, so long gaps can miss some.
- GitHub limits requests without a token.
- Renamed or deleted channels, members-only items.
- "Keep last N" deletes only files that XMD downloaded, after you turn it on.

**Sessions:** 1) model and checks, 2) YouTube, 3) RSS and torrents, 4) GitHub, 5) UI.

**Done when:** a new upload appears in XMD within one check cycle, once.

---

## 8. Search Inside Videos

**What:** Type a spoken word and jump to that moment in your downloaded videos.

**Why:** Very impressive for lectures and long videos. Also produces `.srt` subtitles.

**Design**

- Decode audio with `MediaExtractor` and `MediaCodec` to 16 kHz mono.
- On-device recognition with Vosk; small models are about 40-50 MB per language, downloaded on demand.
- Store words with timestamps in a Room FTS table.
- Open the player at the time (player support for start position varies).
- Run only while charging, resumable.

**Edge cases:** music, noise, mixed languages, several audio tracks, deleted or moved videos, low storage.

**Catches:** accuracy of small models is limited. The native library adds several MB, which works against a small APK. Consider a separate flavor.

**Sessions:** 1-2) audio and recognition, 3) model manager, 4) indexing, 5) search UI, 6) subtitles, 7-8) speed and accuracy.

**Done when:** a clearly spoken word in a lecture is found within a few seconds of its position.

---

## 9. Smart Library

**What:** Warn about duplicates, group series, and help free space.

**Why:** Saves data and storage every week.

**Design**

- Before download: compare URL, size and ETag with history.
- On disk: group by size, then hash the first and last 64 KB, then full SHA-256 for matches.
- Group `S01E02` and "Episode 5" names.
- Cleanup screen: largest, oldest, never opened from XMD.

**Edge cases:** same name but different content, same content with different names, files moved outside the app, storage permission limits.

**Rule:** never delete without confirmation.

**Sessions:** 1) duplicate check, 2) hashing, 3) series grouping, 4) cleanup screen.

**Done when:** re-adding a finished file shows a warning before any data is used.

---

## 10. Phone Swarm

**What:** Several phones each download part of a file and send the parts to one phone.

**Why:** A striking demo.

**Design**

- One coordinator phone, pairing by QR, discovery with NSD.
- Coordinator hands out ranges, helpers return them over the local link, coordinator verifies and merges.

**Edge cases:** helper leaves mid-task, IP-tied links, different file versions, low battery, helper's data limit and consent.

**Catches**

- Phones on the same router share one internet line, so there is no gain.
- Phones using one phone's hotspot also share its connection.
- It helps only if each phone keeps its own internet while linked. Device support varies.
- Testing needs at least two phones.

**Sessions:** 1-2) pairing, 3-4) range hand-out, 5-6) merge and recovery, 7-10) real-device testing.

**Done when:** two phones with separate connections finish clearly faster than one.

---

## References

- Foreground service timeouts: https://developer.android.com/develop/background-work/services/fgs/timeout
- User-initiated data transfer: https://developer.android.com/develop/background-work/background-tasks/uidt
- GitHub release asset digests: https://github.blog/changelog/2025-06-03-releases-now-expose-digests-for-release-assets/
- Vosk models: https://alphacephei.com/vosk/models
