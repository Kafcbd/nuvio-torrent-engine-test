/*
 * Local HTTP loopback test server for Nuvio Mobile.
 * Binds only to 127.0.0.1; it is not exposed to the LAN.
 * Node.js 18+ (built-in fetch and HTTP modules; no npm dependencies).
 */
"use strict";

const http = require("node:http");

const HOST = "127.0.0.1";
const PORT = Number(process.env.PORT || 8765);
const SAMPLE_URL = "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4";

async function loadSampleVideo() {
  const response = await fetch(SAMPLE_URL, {
    headers: { "User-Agent": "Nuvio-Local-HTTP-Test/1.0" },
    redirect: "follow"
  });
  if (!response.ok) {
    throw new Error("Sample video download failed: HTTP " + response.status);
  }
  const contentType = response.headers.get("content-type") || "";
  if (!contentType.toLowerCase().includes("video") && !contentType.toLowerCase().includes("octet-stream")) {
    throw new Error("Sample URL did not return video data (Content-Type: " + contentType + ")");
  }
  const data = Buffer.from(await response.arrayBuffer());
  if (data.length < 1024) throw new Error("Downloaded sample video is unexpectedly small");
  return data;
}

function createServer(video) {
  if (!Buffer.isBuffer(video) || video.length === 0) {
    throw new TypeError("createServer requires a non-empty video Buffer");
  }

  return http.createServer((request, response) => {
    if (request.url === "/health") {
      const body = Buffer.from(JSON.stringify({
        ok: true,
        service: "nuvio-local-http-test",
        videoBytes: video.length
      }));
      response.writeHead(200, {
        "Content-Type": "application/json; charset=utf-8",
        "Content-Length": body.length,
        "Cache-Control": "no-store"
      });
      return response.end(request.method === "HEAD" ? undefined : body);
    }

    if (request.url !== "/test.mp4") {
      response.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      return response.end("Not found");
    }

    const commonHeaders = {
      "Content-Type": "video/mp4",
      "Accept-Ranges": "bytes",
      "Cache-Control": "no-store"
    };

    if (request.method !== "GET" && request.method !== "HEAD") {
      response.writeHead(405, { ...commonHeaders, Allow: "GET, HEAD" });
      return response.end();
    }

    const range = request.headers.range;
    if (range) {
      const match = /^bytes=(\\d*)-(\\d*)$/.exec(range.trim());
      if (!match || (!match[1] && !match[2])) {
        response.writeHead(416, { ...commonHeaders, "Content-Range": "bytes */" + video.length });
        return response.end();
      }

      let start;
      let end;
      if (!match[1]) {
        const suffixLength = Number(match[2]);
        if (!Number.isSafeInteger(suffixLength) || suffixLength <= 0) {
          response.writeHead(416, { ...commonHeaders, "Content-Range": "bytes */" + video.length });
          return response.end();
        }
        start = Math.max(0, video.length - suffixLength);
        end = video.length - 1;
      } else {
        start = Number(match[1]);
        end = match[2] ? Number(match[2]) : video.length - 1;
      }

      if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start >= video.length || start > end) {
        response.writeHead(416, { ...commonHeaders, "Content-Range": "bytes */" + video.length });
        return response.end();
      }
      end = Math.min(end, video.length - 1);
      const chunk = video.subarray(start, end + 1);
      response.writeHead(206, {
        ...commonHeaders,
        "Content-Length": chunk.length,
        "Content-Range": "bytes " + start + "-" + end + "/" + video.length
      });
      return response.end(request.method === "HEAD" ? undefined : chunk);
    }

    response.writeHead(200, {
      ...commonHeaders,
      "Content-Length": video.length
    });
    return response.end(request.method === "HEAD" ? undefined : video);
  });
}

async function main() {
  console.log("[Nuvio Local HTTP Test] Minta MP4 letöltése...");
  const video = await loadSampleVideo();
  const server = createServer(video);
  server.listen(PORT, HOST, () => {
    console.log("[Nuvio Local HTTP Test] Szerver fut: http://" + HOST + ":" + PORT);
    console.log("[Nuvio Local HTTP Test] Egészségellenőrzés: http://" + HOST + ":" + PORT + "/health");
    console.log("[Nuvio Local HTTP Test] Videó: http://" + HOST + ":" + PORT + "/test.mp4");
    console.log("[Nuvio Local HTTP Test] Leállítás: Ctrl+C");
  });
}

if (require.main === module) {
  main().catch((error) => {
    console.error("[Nuvio Local HTTP Test] Hiba:", error && error.message ? error.message : error);
    process.exitCode = 1;
  });
}

module.exports = { createServer, loadSampleVideo };
