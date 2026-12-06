const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
global.crypto = webcrypto;

const core = require("./torrent-core.js");

function bstr(value) {
  const bytes = Buffer.isBuffer(value) ? value : Buffer.from(String(value), "utf8");
  return Buffer.concat([Buffer.from(String(bytes.length) + ":"), bytes]);
}
function bint(value) { return Buffer.from("i" + value + "e"); }
function blist(items) { return Buffer.concat([Buffer.from("l"), ...items, Buffer.from("e")]); }
function bdict(entries) {
  const sorted = entries.slice().sort((a, b) => Buffer.compare(Buffer.from(a[0]), Buffer.from(b[0])));
  const chunks = [Buffer.from("d")];
  for (const [key, value] of sorted) chunks.push(bstr(key), value);
  chunks.push(Buffer.from("e"));
  return Buffer.concat(chunks);
}
function torrentFixture() {
  const info = bdict([
    ["name", bstr("Series.S01.Pack")],
    ["piece length", bint(16384)],
    ["pieces", bstr(Buffer.alloc(20))],
    ["files", blist([
      bdict([["length", bint(100)], ["path", blist([bstr("Series.S01E01.mkv")])]]),
      bdict([["length", bint(200)], ["path", blist([bstr("Series.S01E02.mkv")])]]),
      bdict([["length", bint(50)], ["path", blist([bstr("sample.txt")])]])
    ])]
  ]);
  return bdict([["announce", bstr("https://tracker.invalid/announce")], ["info", info]]);
}

test("decodes a multi-file torrent and keeps the original info bytes", () => {
  const bytes = torrentFixture();
  const parsed = core.decodeBencode(bytes);
  assert.equal(parsed.info.name.toString(), "Series.S01.Pack");
  assert.equal(parsed.infoBytes.length > 0, true);
  assert.equal(core.getTorrentFiles(parsed.info).length, 3);
});

test("selects the requested episode and does not guess among videos", () => {
  const files = core.getTorrentFiles(core.decodeBencode(torrentFixture()).info);
  assert.equal(core.chooseVideoFile(files, { season: 1, episode: 2 }).path, "Series.S01E02.mkv");
  assert.equal(core.chooseVideoFile(files, { season: 3, episode: 9 }), null);
});

test("computes a 40-character info-hash and creates Nuvio's indexed torrent URI", async () => {
  const result = await core.inspectTorrent(torrentFixture(), { season: 1, episode: 2 });
  assert.match(result.infoHash, /^[a-f0-9]{40}$/);
  assert.equal(result.selectedFile.index, 1);
  assert.equal(core.toNuvioTorrentUrl(result.infoHash, result.selectedFile.index),
    "torrent://" + result.infoHash + "/1");
});

test("rejects malformed bencode and invalid file indexes", () => {
  assert.throws(() => core.decodeBencode(Buffer.from("not-bencode")));
  assert.throws(() => core.toNuvioTorrentUrl("bad-hash", 0));
  assert.throws(() => core.toNuvioTorrentUrl("a".repeat(40), -1));
});
