/*
 * Nuvio Mobile localhost HTTP playback test.
 * This deliberately does not use torrents or contact any tracker.
 */
(function () {
  "use strict";

  var LOCAL_VIDEO_URL = "http://127.0.0.1:8765/test.mp4";

  async function getStreams(tmdbId, mediaType, season, episode) {
    console.log("[Nuvio Local HTTP Test] getStreams meghívva", mediaType, tmdbId);
    console.log("[Nuvio Local HTTP Test] Helyi videó URL:", LOCAL_VIDEO_URL);

    return [{
      title: "Nuvio helyi HTTP-kapcsolat teszt",
      name: "Localhost HTTP Test",
      url: LOCAL_VIDEO_URL,
      quality: "360p tesztvideó",
      size: "1 MB",
      provider: "Termux localhost",
      type: "direct"
    }];
  }

  if (typeof module !== "undefined" && module.exports) {
    module.exports = { getStreams: getStreams };
  } else {
    globalThis.getStreams = getStreams;
  }
})();
