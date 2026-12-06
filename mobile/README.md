# Nuvio Mobile torrent engine smoke test

This is the minimal integration test for **Nuvio Mobile 1.1.0-beta.5**. It is separate from the legacy Cloudstream `.cs3` experiment in the repository root.

## Install into Nuvio Mobile

Add this manifest URL as a plugin repository:

`https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/manifest.json`

The manifest exposes one Android movie scraper. Its JavaScript file is fetched from the same directory.

## What the smoke test does

1. Nuvio invokes the scraper's CommonJS `module.exports.getStreams(tmdbId, mediaType, season, episode)`.
2. The plugin creates and logs a `NuvioTorrentEngine` class instance.
3. It downloads the public Big Buck Bunny sample `.torrent` from WebTorrent.
4. It parses the bencoded metadata, computes the v1 SHA-1 info-hash over the exact original `info` dictionary bytes, and chooses the video file.
5. It returns a stream result with both `infoHash` and `torrent://<hash>/<file-index>`. Nuvio Mobile recognizes that URI and routes it to its native P2P engine.

The public sample is listed by WebTorrent at https://webtorrent.io/free-torrents

## Scope and limits

This is an integration smoke test, **not the finished DiabloTorrent adapter**. It tests plugin loading, logging, binary HTTP fetch, torrent metadata parsing, and returning a Nuvio P2P stream. Actual playback still depends on the native engine finding peers/web seeds and the Nuvio app having P2P enabled.

Tracker login, search, result parsing, and private-torrent download will be added only after this minimal path is verified in the mobile app. Never commit tracker credentials or cookies.
