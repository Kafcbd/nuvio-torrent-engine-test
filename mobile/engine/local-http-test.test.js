"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { getStreams } = require("../localhost-test.js");
const { createServer } = require("../local-http-test-server.js");

test("localhost plugin returns the exact loopback MP4 URL", async () => {
  const streams = await getStreams("123", "movie", null, null);
  assert.equal(streams.length, 1);
  assert.equal(streams[0].url, "http://127.0.0.1:8765/test.mp4");
  assert.equal(streams[0].type, "direct");
});

test("local HTTP server exposes a health endpoint", async (t) => {
  const server = createServer(Buffer.from("0123456789"));
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(() => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve())));
  const address = server.address();
  const response = await fetch("http://127.0.0.1:" + address.port + "/health");
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.equal(body.ok, true);
  assert.equal(body.videoBytes, 10);
});

test("local HTTP server supports byte-range requests for seeking", async (t) => {
  const server = createServer(Buffer.from("0123456789"));
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(() => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve())));
  const address = server.address();
  const response = await fetch("http://127.0.0.1:" + address.port + "/test.mp4", {
    headers: { Range: "bytes=3-6" }
  });
  assert.equal(response.status, 206);
  assert.equal(response.headers.get("content-range"), "bytes 3-6/10");
  assert.equal(await response.text(), "3456");
});
