const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
const fs = require("node:fs");
const vm = require("node:vm");

function bstr(value) {
  const bytes = Buffer.isBuffer(value) ? value : Buffer.from(String(value), "utf8");
  return Buffer.concat([Buffer.from(String(bytes.length) + ":"), bytes]);
}
function bint(value) { return Buffer.from("i" + value + "e"); }
function bdict(entries) {
  const sorted = entries.slice().sort((a, b) => Buffer.compare(Buffer.from(a[0]), Buffer.from(b[0])));
  const chunks = [Buffer.from("d")];
  for (const [key, value] of sorted) chunks.push(bstr(key), value);
  chunks.push(Buffer.from("e"));
  return Buffer.concat(chunks);
}
function fixtureTorrent() {
  const info = bdict([
    ["name", bstr("bbb-test.mp4")],
    ["piece length", bint(16384)],
    ["pieces", bstr(Buffer.alloc(20))],
    ["length", bint(12345)]
  ]);
  return bdict([["announce", bstr("https://tracker.invalid/announce")], ["info", info]]);
}

test("Nuvio plugin exports getStreams, logs an engine class and returns a torrent URL", async () => {
  const source = fs.readFileSync(__dirname + "/../diablotorrent-test.js", "utf8");
  const logs = [];
  const torrent = fixtureTorrent();
  const context = {
    module: { exports: {} },
    console: {
      log: (...args) => logs.push(args.join(" ")),
      error: (...args) => logs.push(args.join(" "))
    },
    fetch: async () => ({
      ok: true,
      status: 200,
      arrayBuffer: async () => torrent.buffer.slice(torrent.byteOffset, torrent.byteOffset + torrent.byteLength)
    }),
    crypto: webcrypto,
    TextDecoder,
    TextEncoder,
    Uint8Array,
    ArrayBuffer,
    Number,
    Object,
    String,
    Math,
    RegExp,
    Promise,
    Error,
    TypeError,
    JSON,
    decodeURIComponent,
    escape
  };
  vm.runInNewContext(source, context);
  assert.equal(typeof context.module.exports.getStreams, "function");
  const streams = await context.module.exports.getStreams("603", "movie");
  assert.equal(streams.length, 1);
  assert.match(streams[0].url, /^torrent:\/\/[a-f0-9]{40}\/0$/);
  assert.equal(streams[0].infoHash.length, 40);
  assert.ok(logs.some(line => line.includes("motorosztály létrehozva")));
  assert.ok(logs.some(line => line.includes("stream URL:")));
});
