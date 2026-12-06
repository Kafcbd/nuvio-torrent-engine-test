/*
 * Nuvio Mobile bridge for the Termux WebTorrent streaming prototype.
 * The daemon must already be running on 127.0.0.1:8765.
 */
(function () {
  "use strict";
  var CURRENT_URL = "http://127.0.0.1:8765/current";

  async function getStreams(tmdbId, mediaType, season, episode) {
    try {
      var response = await fetch(CURRENT_URL, { method: "GET", headers: { "Accept": "application/json" } });
      if (!response || !response.ok) {
        console.log("[Nuvio WebTorrent Local] A helyi motor nem áll készen:", response ? response.status : "nincs válasz");
        return [];
      }
      var current = await response.json();
      if (!current || !current.ok || typeof current.streamUrl !== "string" || !/^http:\/\/127\.0\.0\.1:8766\//.test(current.streamUrl)) {
        console.log("[Nuvio WebTorrent Local] Érvénytelen helyi stream válasz");
        return [];
      }
      return [{
        title: current.name || "Helyi WebTorrent stream",
        name: "WebTorrent Local Stream",
        url: current.streamUrl,
        quality: "Torrent stream",
        size: String(current.size || ""),
        provider: "Termux WebTorrent",
        type: "direct"
      }];
    } catch (error) {
      console.log("[Nuvio WebTorrent Local] Helyi motor nem érhető el:", error && error.message ? error.message : error);
      return [];
    }
  }

  if (typeof module !== "undefined" && module.exports) module.exports = { getStreams: getStreams };
  else globalThis.getStreams = getStreams;
})();
