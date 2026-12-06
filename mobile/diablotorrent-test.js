/*
 * Nuvio Mobile torrent metadata core.
 * Compatible with the QuickJS environment in Nuvio 1.1.0-beta.5.
 *
 * A .torrent file is bencoded. The BitTorrent info-hash is SHA-1 over the
 * exact original byte range of the top-level "info" dictionary; re-encoding
 * the parsed object would produce an incorrect hash.
 */
(function (root) {
  "use strict";

  function utf8(bytes) {
    if (typeof TextDecoder !== "undefined") {
      return new TextDecoder("utf-8").decode(bytes);
    }
    var out = "";
    for (var i = 0; i < bytes.length; i++) out += String.fromCharCode(bytes[i]);
    try { return decodeURIComponent(escape(out)); } catch (_) { return out; }
  }

  function asBytes(input) {
    if (input instanceof Uint8Array) return input;
    if (input instanceof ArrayBuffer) return new Uint8Array(input);
    if (ArrayBuffer.isView && ArrayBuffer.isView(input)) {
      return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
    }
    throw new TypeError("Torrent payload must be an ArrayBuffer or Uint8Array");
  }

  function decodeBencode(input) {
    var bytes = asBytes(input);
    var pos = 0;
    var infoStart = -1;
    var infoEnd = -1;

    function parse(depth) {
      if (pos >= bytes.length) throw new Error("Unexpected end of bencoded torrent");
      var token = bytes[pos];

      if (token >= 48 && token <= 57) {
        var lengthStart = pos;
        while (pos < bytes.length && bytes[pos] !== 58) pos++;
        if (pos >= bytes.length) throw new Error("Invalid bencoded byte-string length");
        var lengthText = utf8(bytes.subarray(lengthStart, pos));
        if (!/^(0|[1-9][0-9]*)$/.test(lengthText)) throw new Error("Invalid bencoded byte-string length");
        var length = Number(lengthText);
        if (!Number.isSafeInteger(length) || length < 0 || pos + 1 + length > bytes.length) {
          throw new Error("Bencoded byte-string exceeds torrent payload");
        }
        pos++;
        var value = bytes.subarray(pos, pos + length);
        pos += length;
        return value;
      }

      if (token === 105) {
        pos++;
        var intStart = pos;
        while (pos < bytes.length && bytes[pos] !== 101) pos++;
        if (pos >= bytes.length) throw new Error("Unterminated bencoded integer");
        var integerText = utf8(bytes.subarray(intStart, pos));
        pos++;
        if (!/^-?(0|[1-9][0-9]*)$/.test(integerText)) throw new Error("Invalid bencoded integer");
        var integer = Number(integerText);
        if (!Number.isSafeInteger(integer)) throw new Error("Bencoded integer is out of range");
        return integer;
      }

      if (token === 108) {
        pos++;
        var list = [];
        while (pos < bytes.length && bytes[pos] !== 101) list.push(parse(depth + 1));
        if (pos >= bytes.length) throw new Error("Unterminated bencoded list");
        pos++;
        return list;
      }

      if (token === 100) {
        pos++;
        var dict = Object.create(null);
        while (pos < bytes.length && bytes[pos] !== 101) {
          var keyBytes = parse(depth + 1);
          if (!(keyBytes instanceof Uint8Array)) throw new Error("Bencoded dictionary key is not a byte-string");
          var key = utf8(keyBytes);
          var valueStart = pos;
          var value = parse(depth + 1);
          if (depth === 0 && key === "info") {
            if (infoStart !== -1) throw new Error("Torrent contains duplicate top-level info dictionaries");
            infoStart = valueStart;
            infoEnd = pos;
          }
          dict[key] = value;
        }
        if (pos >= bytes.length) throw new Error("Unterminated bencoded dictionary");
        pos++;
        return dict;
      }

      throw new Error("Invalid bencode token at byte " + pos);
    }

    var value = parse(0);
    if (pos !== bytes.length) throw new Error("Unexpected trailing bytes after torrent metadata");
    if (!value || Array.isArray(value) || typeof value !== "object" || !value.info || Array.isArray(value.info) || value.info instanceof Uint8Array || typeof value.info !== "object" || infoStart < 0 || infoEnd <= infoStart) {
      throw new Error("Torrent has no valid top-level info dictionary");
    }
    return {
      value: value,
      info: value.info,
      infoBytes: bytes.subarray(infoStart, infoEnd)
    };
  }

  function decodePath(parts) {
    return (parts || []).map(function (part) {
      return part instanceof Uint8Array ? utf8(part) : String(part);
    }).join("/");
  }

  function getTorrentFiles(info) {
    if (!info || typeof info !== "object") throw new Error("Torrent info dictionary is missing");
    var files = [];
    if (Array.isArray(info.files)) {
      info.files.forEach(function (file, index) {
        if (!file || !Array.isArray(file.path)) return;
        files.push({
          index: index,
          path: decodePath(file.path),
          length: Number(file.length || 0)
        });
      });
    } else if (typeof info.length === "number") {
      files.push({
        index: 0,
        path: info.name instanceof Uint8Array ? utf8(info.name) : String(info.name || "video"),
        length: Number(info.length)
      });
    }
    return files;
  }

  function isVideo(path) {
    return /\.(mkv|mp4|m4v|avi|webm|mov|ts|m2ts)$/i.test(path || "");
  }

  function normalizeText(value) {
    return String(value || "")
      .normalize("NFD")
      .replace(/[\u0300-\u036f]/g, "")
      .toLowerCase()
      .replace(/[^a-z0-9]+/g, " ")
      .trim();
  }

  function chooseVideoFile(files, query) {
    var videos = (files || []).filter(function (file) { return isVideo(file.path); });
    if (!videos.length) return null;
    if (videos.length === 1) return videos[0];

    var q = query || {};
    var season = Number(q.season);
    var episode = Number(q.episode);
    if (Number.isInteger(season) && season > 0 && Number.isInteger(episode) && episode > 0) {
      var marker = new RegExp("s0*" + season + "[ ._-]*e0*" + episode + "(?:\\D|$)", "i");
      var match = videos.find(function (file) { return marker.test(file.path); });
      if (match) return match;
      var alternate = new RegExp("(?:season[ ._-]*0*" + season + "[ ._-]*episode[ ._-]*0*" + episode + ")(?:\\D|$)", "i");
      match = videos.find(function (file) { return alternate.test(file.path); });
      if (match) return match;
    }

    var title = normalizeText(q.title);
    if (title) {
      var matching = videos.filter(function (file) {
        return normalizeText(file.path).indexOf(title) >= 0;
      });
      if (matching.length === 1) return matching[0];
    }

    // Never silently pick an arbitrary episode from a multi-video torrent.
    return null;
  }

  async function inspectTorrent(input, query) {
    var parsed = decodeBencode(input);
    var digest = await crypto.subtle.digest("SHA-1", parsed.infoBytes);
    var hashBytes = new Uint8Array(digest);
    var infoHash = Array.prototype.map.call(hashBytes, function (byte) {
      return byte.toString(16).padStart(2, "0");
    }).join("");
    var files = getTorrentFiles(parsed.info);
    return {
      infoHash: infoHash,
      files: files,
      selectedFile: chooseVideoFile(files, query || {})
    };
  }

  function toNuvioTorrentUrl(infoHash, fileIndex) {
    if (!/^[a-f0-9]{40}$/i.test(String(infoHash || ""))) {
      throw new Error("Invalid v1 BitTorrent info-hash");
    }
    if (!Number.isInteger(fileIndex) || fileIndex < 0) {
      throw new Error("A valid torrent file index is required");
    }
    // Nuvio Mobile 1.1.0-beta.5 parses torrent://<infoHash>/<fileIndex>
    // into StreamItem.p2pInfoHash and StreamItem.p2pFileIdx.
    return "torrent://" + infoHash.toLowerCase() + "/" + fileIndex;
  }

  var api = {
    decodeBencode: decodeBencode,
    getTorrentFiles: getTorrentFiles,
    chooseVideoFile: chooseVideoFile,
    inspectTorrent: inspectTorrent,
    toNuvioTorrentUrl: toNuvioTorrentUrl
  };

  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.NuvioTorrentCore = api;
})(typeof globalThis !== "undefined" ? globalThis : this);


(function () {
  "use strict";
  var TEST_TORRENT_URL = "https://webtorrent.io/torrents/big-buck-bunny.torrent";

  class NuvioTorrentEngine {
    constructor(torrentUrl) {
      this.torrentUrl = torrentUrl || TEST_TORRENT_URL;
      console.log("[NuvioTorrentEngine] motorosztály létrehozva");
    }

    async getTestStream() {
      console.log("[NuvioTorrentEngine] teszt torrent letöltése:", this.torrentUrl);
      var response = await fetch(this.torrentUrl, {
        method: "GET",
        headers: { "Accept": "application/x-bittorrent, application/octet-stream" }
      });
      if (!response || !response.ok) {
        throw new Error("Test torrent HTTP hiba: " + (response ? response.status : "nincs válasz"));
      }

      var torrentBytes = await response.arrayBuffer();
      if (!torrentBytes || torrentBytes.byteLength === 0) throw new Error("A teszt torrent üres");

      var metadata = await NuvioTorrentCore.inspectTorrent(torrentBytes, { title: "bbb" });
      if (!metadata.selectedFile) {
        throw new Error("A teszt torrentben nem sikerült egyértelmű videófájlt választani");
      }

      var streamUrl = NuvioTorrentCore.toNuvioTorrentUrl(metadata.infoHash, metadata.selectedFile.index);
      console.log("[NuvioTorrentEngine] infoHash:", metadata.infoHash);
      console.log("[NuvioTorrentEngine] kiválasztott fájl:", metadata.selectedFile.path);
      console.log("[NuvioTorrentEngine] stream URL:", streamUrl);

      return {
        title: "Big Buck Bunny – nyilvános torrentteszt",
        name: "Nuvio Torrent Engine Test",
        url: streamUrl,
        infoHash: metadata.infoHash,
        provider: "Nuvio Torrent Engine Test",
        type: "torrent",
        quality: "public test",
        size: String(metadata.selectedFile.length)
      };
    }
  }

  async function getStreams(tmdbId, mediaType, season, episode) {
    console.log("[NuvioTorrentEngine] getStreams meghívva", mediaType, tmdbId);
    try {
      return [await new NuvioTorrentEngine(TEST_TORRENT_URL).getTestStream()];
    } catch (error) {
      console.error("[NuvioTorrentEngine] teszt sikertelen:", error && error.message ? error.message : error);
      return [];
    }
  }

  if (typeof module !== "undefined" && module.exports) module.exports = { getStreams: getStreams };
  else globalThis.getStreams = getStreams;
})();
