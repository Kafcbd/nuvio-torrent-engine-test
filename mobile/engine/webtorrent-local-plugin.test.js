const test = require("node:test");
const assert = require("node:assert/strict");
const plugin = require("../webtorrent-local-plugin.js");

test("returns the daemon's loopback stream URL", async () => {
  const originalFetch = global.fetch;
  global.fetch = async () => ({
    ok: true,
    json: async () => ({
      ok: true,
      name: "Sample video.mkv",
      size: 123456,
      streamUrl: "http://127.0.0.1:8766/webtorrent/hash/Sample%20video.mkv"
    })
  });
  try {
    const result = await plugin.getStreams("1", "movie");
    assert.equal(result.length, 1);
    assert.equal(result[0].url, "http://127.0.0.1:8766/webtorrent/hash/Sample%20video.mkv");
    assert.equal(result[0].provider, "Termux WebTorrent");
  } finally {
    global.fetch = originalFetch;
  }
});

test("rejects non-loopback URLs", async () => {
  const originalFetch = global.fetch;
  global.fetch = async () => ({
    ok: true,
    json: async () => ({ ok: true, streamUrl: "http://192.168.1.5:8766/video.mp4" })
  });
  try {
    assert.deepEqual(await plugin.getStreams("1", "movie"), []);
  } finally {
    global.fetch = originalFetch;
  }
});
