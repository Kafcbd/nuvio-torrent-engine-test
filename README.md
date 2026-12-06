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


## TV native-engine proof of concept

The TV DEX build is kept separate from the mobile JavaScript plugin. Its repository entry point is:

```
https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/tv-repo.json
```

Install **Nuvio TV Native Engine Test** in Nuvio TV, search for **Nuvio engine test**, and play the Big Buck Bunny sample. This checks that the TV DEX can resolve the host-provided Nuvio Engine classes, create its own engine instance, and return a playable loopback stream without modifying the Nuvio APK.

This is still a public-sample proof of concept. It does not log in to DiabloTorrent, contact its tracker, or use private account credentials. The TV torrent preflight parser is separately unit-tested and rejects torrents without `private=1` or with multiple distinct tracker URLs.
