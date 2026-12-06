# DiabloTorrent → Nuvio Mobile

This folder is the **mobile JavaScript-plugin implementation track**. It is separate from the legacy Cloudstream `.cs3` loader test in the repository root.

## Target contract

Target app: **Nuvio Mobile 1.1.0-beta.5**.

Nuvio Mobile already owns the torrent transport and local HTTP playback. A scraper result must carry both:

- `infoHash`: the v1 BitTorrent info-hash;
- `url`: `torrent://<40-hex-info-hash>/<file-index>`.

The mobile app's `StreamItem` parser recognizes this URI and derives both the P2P hash and file index. The scraper does not bundle a second torrent client or attempt to play a magnet URL as ordinary HTTP media.

## Torrent metadata core

`engine/torrent-core.js` contains the first implementation unit:

- bounded, strict bencode parsing from binary torrent bytes;
- exact extraction of the original top-level `info` byte range;
- SHA-1 info-hash calculation over those exact bytes;
- single-file and multi-file torrent file enumeration;
- conservative video-file selection, including SxxEyy episode matching;
- Nuvio's `torrent://hash/index` playback URI builder.

It deliberately refuses to select an arbitrary file when a torrent contains multiple video files and no reliable episode/title match exists.

## DiabloTorrent site adapter status

The tracker redirects anonymous visitors to its login page. The authenticated search form, result markup, and torrent-download URL still need to be verified against a real logged-in session before the site adapter can be considered functional. Do not commit account passwords, cookies, passkeys, or tracker passkeys to this repository.

## Validation

The core is written as plain JavaScript and can be loaded by Node.js tests as well as bundled into the Nuvio QuickJS plugin. The mobile plugin manifest and the tracker-specific adapter will be added after the authenticated DiabloTorrent search/download flow is verified.
