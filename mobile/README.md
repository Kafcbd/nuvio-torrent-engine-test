# Nuvio Mobile tests

This directory contains separate smoke tests for **Nuvio Mobile 1.1.0-beta.5**. They are independent from the legacy Cloudstream `.cs3` experiment in the repository root.

## Install the test repository in Nuvio Mobile

Add this manifest URL as a plugin repository:

`https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/manifest.json`

The manifest exposes three Android movie scrapers:

- **Nuvio Torrent Engine Test** — metadata parsing and Nuvio native P2P URL smoke test.
- **Nuvio Local HTTP Test** — loopback playback test using a sample MP4.
- **Nuvio WebTorrent Local Stream Test** — playback from a torrent managed by a separate WebTorrent process in Termux.

## Termux WebTorrent local-stream prototype

This is a proof-of-concept, not yet a DiabloTorrent integration. It accepts a local `.torrent` file, uses only the tracker URLs embedded in that file, and exposes the selected file through WebTorrent's HTTP streaming server.

Privacy defaults are explicit: DHT, LSD, PEX, web seeds, UPnP and NAT-PMP are disabled; the torrent is forced into private mode. Tracker URLs are never printed because private announce URLs can contain passkeys. The servers bind only to `127.0.0.1`.

Requirements: Node.js 20+ and npm in Termux.

1. Create a working folder and download the two runtime files:

   ```sh
   mkdir -p ~/nuvio-webtorrent
   cd ~/nuvio-webtorrent
   curl -L --fail -o package.json https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/package.json
   curl -L --fail -o webtorrent-local-stream.mjs https://raw.githubusercontent.com/Kafcbd/nuvio-torrent-engine-test/feature/diablotorrent-mobile-plugin/mobile/webtorrent-local-stream.mjs
   npm install
   ```

   This installs WebTorrent into the Termux working folder only. It does not install or modify Nuvio.

2. Start the engine with a local torrent file and its video file index:

   ```sh
   node webtorrent-local-stream.mjs /path/to/test.torrent 0
   ```

   The engine exposes its status at `http://127.0.0.1:8765/current` and the video stream on `http://127.0.0.1:8766`. Keep Termux running during playback.

3. In Nuvio, refresh the plugin repository, enable **Nuvio WebTorrent Local Stream Test**, then select its source. The plugin reads the current stream URL from the local daemon.

The plugin-to-daemon localhost fetch is a separate compatibility check; the earlier successful playback test proved the Nuvio player's localhost HTTP access, not yet the QuickJS plugin fetch bridge.

Do not use this prototype with a private tracker until its client whitelist/rules have been checked. The private-mode settings prevent DHT/PEX/LSD and public web-seed discovery, but cannot establish whether the tracker permits WebTorrent as a client. Never put tracker passwords, passkeys, or cookies in the repository.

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

## What a successful local HTTP test proves

A successful playback confirms that the installed Nuvio player can fetch and play an HTTP video from a loopback service running in Termux on the same phone. It does not prove that the plugin runtime can fetch loopback URLs or that a torrent engine is compatible with DiabloTorrent.

## Existing torrent metadata smoke test

The existing `diablotorrent-test.js` remains unchanged. It fetches a public sample `.torrent`, parses its bencoded metadata, computes the v1 SHA-1 info-hash over the exact original `info` dictionary bytes, selects a video file, and returns a `torrent://<hash>/<file-index>` URL. It does not download torrent payload data itself.
