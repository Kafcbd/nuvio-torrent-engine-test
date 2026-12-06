/*
 * Termux-side WebTorrent streaming prototype for Nuvio Mobile.
 * Usage: node mobile/webtorrent-local-stream.mjs /path/to/file.torrent [file-index]
 *
 * Binds both servers to loopback only. No tracker credentials are stored or logged.
 * Privacy controls are explicit: DHT, LSD, PEX, web seeds and NAT port mapping off.
 * Only trackers already present in the supplied .torrent file are used.
 */
import fs from "node:fs/promises";
import http from "node:http";
import path from "node:path";
import WebTorrent from "webtorrent";

const HOST = "127.0.0.1";
const API_PORT = Number(process.env.API_PORT || 8765);
const STREAM_PORT = Number(process.env.STREAM_PORT || 8766);
const torrentPath = process.argv[2];
const fileIndex = Number(process.argv[3] || 0);

if (!torrentPath) {
  console.error("Használat: node mobile/webtorrent-local-stream.mjs /útvonal/a.torrent [fájl-index]");
  process.exit(2);
}
if (!Number.isInteger(fileIndex) || fileIndex < 0) {
  console.error("Érvénytelen fájlindex.");
  process.exit(2);
}

const absoluteTorrentPath = path.resolve(torrentPath);
const torrentBytes = await fs.readFile(absoluteTorrentPath);
if (!torrentBytes.length) throw new Error("A torrentfájl üres.");

const client = new WebTorrent({
  tracker: true,
  dht: false,
  lsd: false,
  utPex: false,
  natUpnp: false,
  natPmp: false,
  webSeeds: false
});

let current = null;
const streamServer = client.createServer({ hostname: HOST });
const apiServer = http.createServer((req, res) => {
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("Access-Control-Allow-Origin", "*");
  if (req.method !== "GET" && req.method !== "HEAD") {
    res.writeHead(405, { Allow: "GET, HEAD" });
    return res.end();
  }
  if (req.url === "/health") {
    const body = Buffer.from(JSON.stringify({ ok: true, service: "nuvio-webtorrent-local", ready: Boolean(current) }));
    res.writeHead(200, { "Content-Type": "application/json", "Content-Length": body.length });
    return res.end(req.method === "HEAD" ? undefined : body);
  }
  if (req.url === "/current") {
    if (!current) {
      res.writeHead(503, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ ok: false, error: "Torrent még nem áll készen" }));
    }
    const body = Buffer.from(JSON.stringify(current));
    res.writeHead(200, { "Content-Type": "application/json", "Content-Length": body.length });
    return res.end(req.method === "HEAD" ? undefined : body);
  }
  res.writeHead(404);
  res.end();
});

let shuttingDown = false;
async function shutdown() {
  if (shuttingDown) return;
  shuttingDown = true;
  apiServer.close();
  streamServer.close();
  await new Promise(resolve => client.destroy(() => resolve()));
}
process.once("SIGINT", () => shutdown().finally(() => process.exit(0)));
process.once("SIGTERM", () => shutdown().finally(() => process.exit(0)));

await new Promise((resolve, reject) => {
  streamServer.server.once("error", reject);
  streamServer.server.listen(STREAM_PORT, HOST, resolve);
});
await new Promise((resolve, reject) => {
  apiServer.once("error", reject);
  apiServer.listen(API_PORT, HOST, resolve);
});

console.log("[WebTorrent] Loopback HTTP szerver elindult.");
console.log("[WebTorrent] Torrentfájl betöltése…");

const torrent = client.add(new Uint8Array(torrentBytes), {
  private: true,
  dht: false,
  lsd: false,
  utPex: false,
  webSeeds: false,
  path: path.join(path.dirname(absoluteTorrentPath), "nuvio-webtorrent-data")
});

torrent.once("error", error => {
  console.error("[WebTorrent] Torrent hiba:", error.message);
  shutdown().finally(() => process.exit(1));
});

await new Promise((resolve, reject) => {
  torrent.once("ready", resolve);
  torrent.once("error", reject);
});

const file = torrent.files[fileIndex];
if (!file) {
  await shutdown();
  throw new Error("Nincs ilyen fájlindex a torrentben. Elérhető fájlok: " + torrent.files.length);
}

const rawUrl = file.streamURL;
const streamUrl = /^https?:\/\//i.test(rawUrl)
  ? rawUrl
  : `http://${HOST}:${STREAM_PORT}${rawUrl.startsWith("/") ? "" : "/"}${rawUrl}`;

current = {
  ok: true,
  name: file.name,
  size: file.length,
  infoHash: torrent.infoHash,
  streamUrl
};

console.log("[WebTorrent] Torrent:", torrent.name);
console.log("[WebTorrent] Privát mód kényszerítve; DHT/PEX/LSD/web seed kikapcsolva.");
console.log("[WebTorrent] Beágyazott tracker URL-ek száma:", torrent.announce.length, "(URL-eket nem írunk ki, mert passkey-t tartalmazhatnak)");
console.log("[WebTorrent] Kiválasztott fájl:", file.name);
console.log("[WebTorrent] Nuvio stream URL:", streamUrl);
console.log("[WebTorrent] API: http://" + HOST + ":" + API_PORT + "/current");
console.log("[WebTorrent] A folyamatot lejátszás közben futva kell hagyni.");
