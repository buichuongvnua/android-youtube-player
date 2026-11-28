// Runs inside the YouTube embed frame and makes the video louder than the 100% the player allows,
// by routing its sound through Web Audio. Talks to ayp_youtube_player.html through postMessage.
(function () {
  if (window === window.parent || location.pathname.indexOf('/embed') !== 0) return;

  var percent = 100;
  var context = null;
  var gain = null;
  var limiter = null;
  var limiting = false;
  var routed = new WeakSet();

  function createGraph() {
    var AudioContextClass = window.AudioContext || window.webkitAudioContext;
    if (!AudioContextClass) return;
    context = new AudioContextClass();
    gain = context.createGain();
    // Only holds back the peaks that would otherwise distort.
    limiter = context.createDynamicsCompressor();
    limiter.threshold.value = -3;
    limiter.knee.value = 0;
    limiter.ratio.value = 20;
    limiter.attack.value = 0.003;
    limiter.release.value = 0.25;
    limiter.connect(context.destination);
    gain.connect(context.destination);
  }

  function useLimiter(use) {
    if (limiting === use) return;
    limiting = use;
    gain.disconnect();
    gain.connect(use ? limiter : context.destination);
  }

  function sync() {
    try {
      var video = document.querySelector('video');
      // The sound is left untouched until a boost is asked for.
      if (!video || (!context && percent <= 100)) return;
      if (!context) createGraph();
      if (!context) return;
      // Never route into a context that is not running: the video would play silent.
      if (context.state !== 'running') {
        context.resume();
        return;
      }
      if (!routed.has(video)) {
        // A cross-origin source is silent in Web Audio; YouTube streams are blob: URLs.
        if ((video.currentSrc || '').indexOf('blob:') !== 0) return;
        context.createMediaElementSource(video).connect(gain);
        routed.add(video);
      }
      useLimiter(percent > 100);
      gain.gain.value = percent / 100;
    } catch (e) {}
  }

  window.addEventListener('message', function (event) {
    if (event.source !== window.parent || !event.data || event.data.ayp !== 'setVolumeBoost') return;
    percent = Number(event.data.percent) || 100;
    sync();
  });

  window.parent.postMessage({ ayp: 'volumeFrameReady' }, '*');
  setInterval(sync, 500);
})();
