// Runs inside the YouTube embed frame. The public IFrame API ignores quality requests,
// only the player element inside this frame can list and change them.
// Talks to ayp_youtube_player.html through postMessage.
(function () {
  if (window === window.parent || location.pathname.indexOf('/embed') !== 0) return;

  // highest first
  var ORDER = ['highres', 'hd2880', 'hd2160', 'hd1440', 'hd1080', 'hd720', 'large', 'medium', 'small', 'tiny'];
  var desired = null;
  var applied = '';
  var reported = '';

  function readQualities(player) {
    var seen = {};
    var result = [];
    (player.getAvailableQualityData() || []).forEach(function (item) {
      if (item.isPlayable === false || ORDER.indexOf(item.quality) < 0 || seen[item.quality]) return;
      seen[item.quality] = true;
      result.push({ key: item.quality, label: item.qualityLabel });
    });
    return result.sort(function (a, b) { return ORDER.indexOf(a.key) - ORDER.indexOf(b.key); });
  }

  // The requested quality, otherwise the closest lower one, otherwise the lowest available.
  function resolve(quality, qualities) {
    var wanted = ORDER.indexOf(quality);
    if (wanted < 0) return 'auto';
    for (var i = 0; i < qualities.length; i++) {
      if (ORDER.indexOf(qualities[i].key) >= wanted) return qualities[i].key;
    }
    return qualities[qualities.length - 1].key;
  }

  var reportedSize = '';

  // Lets the app tell vertical videos apart; the IFrame API does not expose the video's size.
  function reportVideoSize() {
    var video = document.querySelector('video');
    if (!video || !video.videoWidth || !video.videoHeight) return;
    var size = video.videoWidth + 'x' + video.videoHeight;
    if (size === reportedSize) return;
    reportedSize = size;
    window.parent.postMessage({ ayp: 'videoSize', width: video.videoWidth, height: video.videoHeight }, '*');
  }

  function sync() {
    try {
      reportVideoSize();

      var player = document.getElementById('movie_player');
      if (!player || !player.getAvailableQualityData) return;

      var qualities = readQualities(player);
      if (desired !== null && qualities.length && player.setPlaybackQualityRange) {
        var videoId = (player.getVideoData && player.getVideoData().video_id) || '';
        var target = resolve(desired, qualities);
        var preferred = player.getPreferredQuality && player.getPreferredQuality();
        if (applied !== videoId + '|' + target || (preferred && preferred !== target)) {
          applied = videoId + '|' + target;
          player.setPlaybackQualityRange(target, target);
        }
      }

      var active = qualities.length ? player.getPlaybackQuality() : '';
      var state = JSON.stringify([qualities, active]);
      if (state !== reported) {
        reported = state;
        window.parent.postMessage({ ayp: 'qualityState', qualities: qualities, active: active }, '*');
      }
    } catch (e) {}
  }

  window.addEventListener('message', function (event) {
    if (event.source !== window.parent || !event.data || event.data.ayp !== 'setQuality') return;
    desired = String(event.data.quality);
    sync();
  });

  window.parent.postMessage({ ayp: 'qualityFrameReady' }, '*');
  setInterval(sync, 500);
})();
