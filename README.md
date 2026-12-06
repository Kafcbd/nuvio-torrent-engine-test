# Nuvio Torrent Engine Test

This repository builds a minimal external Cloudstream DEX plugin for Nuvio.

## What it tests

1. Nuvio discovers and loads a `.cs3` DEX extension.
2. The extension resolves the host-provided `com.nuvio.engine` classes through the parent classloader.
3. The extension creates a separate `NuvioEngine` instance using the native library already bundled in the Nuvio APK.
4. It downloads the public-domain Big Buck Bunny sample torrent, passes the original torrent bytes to `addTorrent()`, selects the MP4 file and calls `prepareStream()`.
5. It returns the engine's loopback HTTP URL to the Nuvio player.

The test uses a separate data/cache directory, an automatically assigned listen port, and disabled uploads. It does not use any private tracker credentials or private torrent.

## Install

Add this repository URL to Nuvio's external plugin repositories:

```
https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/main/repo.json
```

Install **Nuvio Torrent Engine Test**, search for **Nuvio engine test**, and open the Big Buck Bunny result.

GitHub Actions builds the `.cs3` file on each push to `main` and attaches it to a GitHub Release.

## Lifecycle

The engine instance is intentionally retained for the app process lifetime because the current external-plugin API does not expose a reliable playback-ended callback. This test is for a public torrent only.

## Security

No tracker credentials, cookies, passkeys, or user data belong in this repository.
