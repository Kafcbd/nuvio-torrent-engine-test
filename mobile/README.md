# Nuvio Mobile tests

This directory contains separate smoke tests for **Nuvio Mobile 1.1.0-beta.5**. They are independent from the legacy Cloudstream `.cs3` experiment in the repository root.

## Install the test repository in Nuvio Mobile

Add this manifest URL as a plugin repository:

`https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/manifest.json`

The manifest exposes two Android movie scrapers:

- **Nuvio Torrent Engine Test** — the existing public-torrent metadata/P2P smoke test.
- **Nuvio Local HTTP Test** — a separate loopback playback test that returns `http://127.0.0.1:8765/test.mp4`.

The existing torrent test file and behavior are unchanged.

## Local HTTP playback test (Termux)

This test does not use torrents, trackers, credentials, or the Nuvio native P2P engine. It checks whether the Nuvio player can reach a video served by a separate process on the same Android device.

Requirements: Node.js 18 or newer in Termux. The server uses only built-in Node.js modules.

1. Download the server script in Termux:

   ```sh
   curl -L --fail -o local-http-test-server.js https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/local-http-test-server.js
   ```

2. Start it:

   ```sh
   node local-http-test-server.js
   ```

   On first start it downloads a small, approximately 1 MB public sample MP4 into memory. It then binds **only** to `127.0.0.1:8765`; it is not exposed to the Wi-Fi/LAN. Keep this Termux session running during playback.

3. Confirm the server reports these addresses:

   - Health: `http://127.0.0.1:8765/health`
   - Video: `http://127.0.0.1:8765/test.mp4`

4. In Nuvio, refresh the already-added plugin repository and enable **Nuvio Local HTTP Test**. Open a movie and select the source named **Nuvio helyi HTTP-kapcsolat teszt**.

5. Expected result: the short sample video starts playing. The server supports HTTP byte-range requests (206) so the player can request segments and seek.

Stop the server with `Ctrl+C`. If the sample download fails, the server exits with an error and does not start.

## What a successful test proves

A successful playback confirms that the installed Nuvio player can fetch and play an HTTP video from a loopback service running in Termux on the same phone. It also confirms that the test server's byte-range responses work in the actual player path.

It does **not** prove that a torrent client is compatible with DiabloTorrent, that private-tracker rules permit a particular client, or that a torrent engine can expose an in-progress file safely. Those remain separate checks.

## Existing torrent-engine smoke test

1. Nuvio invokes `module.exports.getStreams(tmdbId, mediaType, season, episode)`.
2. The plugin creates and logs a `NuvioTorrentEngine` class instance.
3. It downloads the public Big Buck Bunny sample `.torrent` from WebTorrent.
4. It parses the bencoded metadata, computes the v1 SHA-1 info-hash over the exact original `info` dictionary bytes, and chooses the video file.
5. It returns a stream result with `infoHash` and `torrent://<hash>/<file-index>`.

This is an integration smoke test, not the finished DiabloTorrent adapter. Never commit tracker credentials or cookies.
