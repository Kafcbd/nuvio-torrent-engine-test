# Nuvio Torrent Engine Test

This repository builds a minimal external Cloudstream DEX plugin for **Nuvio 1.1.0-beta.5**.

## What it tests

1. Nuvio discovers and loads a `.cs3` DEX extension.
2. The extension resolves the host-provided `com.nuvio.engine` classes through the parent classloader.
3. The extension creates a separate `NuvioEngine` instance using the native library already bundled in the Nuvio APK.
4. It downloads the public-domain Big Buck Bunny sample torrent, passes the original torrent bytes to `addTorrent()`, selects the MP4 file and calls `prepareStream()`.
5. It returns the engine's loopback HTTP URL to the Nuvio player.

The build is pinned to the exact `lib-nuvio-engine-android-0.1.4.aar` shipped in the Nuvio `1.1.0-beta.5` tag. Do not change this dependency to the moving `dev` branch unless the target Nuvio app version is changed too.

The test uses a separate data/cache directory, an automatically assigned listen port, and disabled uploads. It does not use any private tracker credentials or private torrent.

## Install

Add this repository URL to Nuvio's external plugin repositories:

```
https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/main/repo.json
```

Install **Nuvio Torrent Engine Test**, search for **Nuvio engine test**, and open the Big Buck Bunny result.

The repository manifest points to the absolute raw URL for `plugins.json`, which points to the generated `dist/nuvio-torrent-engine-test.cs3` artifact. The root `manifest.json` is a separate direct-list alternative; it is not referenced by `repo.json`. Use the `repo.json` URL above as the canonical repository entry point. The build workflow verifies that the published raw artifact is byte-for-byte identical to the validated build.

## Build and validation

GitHub Actions builds against the pinned Nuvio host API on each push to `main`, validates the resulting `.cs3` ZIP structure and plugin entry-point manifest, publishes the artifact to `dist/`, and attaches it to a GitHub Release.

A successful build confirms compile-time API compatibility and package structure. Actual runtime loading and torrent playback still need to be tested inside the target Nuvio app.

## Lifecycle

The engine instance is intentionally retained for the app process lifetime because the current external-plugin API does not expose a reliable playback-ended callback. This test is for a public torrent only.

## Security

No tracker credentials, cookies, passkeys, or user data belong in this repository.


## DiabloTorrent for Nuvio TV

The TV DEX provider searches the user's DiabloTorrent account through a separate Vercel API and streams the original private `.torrent` bytes through Nuvio's built-in native engine. The TV does not need the tracker username or password.

Install the external repository in Nuvio TV using:

```
https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/tv-repo.json
```

Refresh the repository, install **DiabloTorrent — Nuvio TV**, then search for a movie or series title. The provider downloads only the small torrent metadata file through the API; video payload data is exchanged directly by the Nuvio native engine with the torrent swarm.

Safety checks before playback:
- The original torrent must contain `private=1`.
- Its announce metadata must contain exactly one distinct tracker URL, hosted on `diablotorrent.net` or a subdomain.
- The original torrent bytes are passed unchanged to Nuvio Engine; magnets and public trackers are not added.
- Engine uploads are disabled.

The DiabloTorrent username and password remain in Vercel environment variables. The API client token is embedded in the external plugin package, so it is extractable by someone who obtains the package; the API applies per-IP rate limiting, and the tracker password itself is never sent to the TV or committed to this repository. Rotate the API token if the package is redistributed beyond its intended use.

The provider supports movie and TV-series search. For recognized series releases (for example S01E02, S01 season packs, or 1x02), opening the result reads the torrent's file list and exposes matching video files as selectable episodes. Each selected episode is mapped back to its exact file inside the original private torrent. Video files and releases explicitly marked above 1080p (1440p, 2160p/4K, 8K/UHD) are excluded; 1080p and lower remain eligible. Quality labels are extracted from release/file names and shown on the source link when present. Series grouping depends on standard season/episode naming in the release title or files.


## DiabloTorrent source selection and bitrate metadata

The TV provider returns one exact-title search result per media type, carrying the matching tracker releases as separate manually selectable links. Before packaging the results, it applies an advisory 100-point ranking: title match (25), resolution (20), bitrate (20), seed availability (20), audio tags (10), and parsed NFO completeness (5). This ordering is only a recommendation; no source is auto-selected. 1080p is preferred, 720p remains eligible, and only content confirmed above 1080p is excluded.

For each release, the provider reads the torrent detail page and retrieves the NFO through the tracker's NFO tab or its linked endpoint. Parsed MediaInfo is used for video resolution, video bitrate (or overall bitrate when the video rate is unavailable), codec, and the 1080p ceiling. The tracker requires an NFO for uploads, so a missing NFO result indicates an extraction/parser issue to diagnose rather than an assumed missing upload. Releases/files explicitly above 1080p remain excluded; 720p and 1080p remain eligible.

The API batches detail-page inspection and bounded torrent metadata downloads to reduce repeated tracker logins. Torrent video data still travels directly between the Nuvio native engine and the private swarm; Vercel handles only tracker authentication, search, NFO/detail inspection, and small torrent metadata files. NFO availability and completeness depend on what the tracker uploader supplied, so missing bitrate values are shown as unknown rather than estimated from file size.

Movie and series search responses are both emitted with the same exact TMDB title; Nuvio selects the matching media type. For series, torrent file lists are combined by season/episode, and multiple release variants for the same episode are retained as separate selectable sources. Episode numbering uses season/episode labels in release titles and file names, with file-order fallback for season packs that do not encode episode numbers. For a selected episode, the provider maps the selection to that exact file path in the torrent; it does not apply a total-torrent-size filter.
