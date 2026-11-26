// Injected into https://m.youtube.com/watch pages loaded by WatchPageFallback.
// Fills the screen with YouTube's own player, hides the page around it, and drives the
// <video> element through the same JS function names / bridge calls as ayp_youtube_player.html.
// YouTube's ads are left untouched: while an ad shows, the page's ad UI stays visible and the
// app is told (AypWatch.onAd) so it can step its own controls out of the way.
(function () {
  if (window.__ayp) return;

  var CSS =
    'html,body{background:#000!important;overflow:hidden!important}' +
    '#player-container-id{position:fixed!important;top:0!important;left:0!important;right:0!important;bottom:0!important;' +
    'width:100vw!important;height:100vh!important;max-height:none!important;margin:0!important;padding:0!important;' +
    'z-index:2147483646!important;background:#000!important;transform:none!important}' +
    '#player-container-id #player,#player-container-id #movie_player,#player-container-id .html5-video-container{' +
    'width:100%!important;height:100%!important;padding:0!important;margin:0!important}' +
    '#movie_player video.html5-main-video{width:100%!important;height:100%!important;left:0!important;top:0!important;object-fit:contain!important}' +
    '#movie_player:not(.ad-showing) .player-controls-background,' +
    '#movie_player:not(.ad-showing) .player-controls-content,' +
    '#movie_player:not(.ad-showing) .player-controls-top,' +
    '#movie_player:not(.ad-showing) .player-controls-bottom,' +
    '#movie_player:not(.ad-showing) .ytp-unmute,' +
    '#movie_player:not(.ad-showing) .ytp-ce-element,' +
    '#movie_player:not(.ad-showing) .ytp-paid-content-overlay{display:none!important}';
  var CC_OFF_CSS = '.ytp-caption-window-container,.caption-window,.ytp-caption-segment,.captions-text{display:none!important}';

  function addStyle() {
    if (document.getElementById('__ayp_style')) return;
    var root = document.head || document.documentElement;
    if (!root) return;
    var s = document.createElement('style');
    s.id = '__ayp_style';
    s.textContent = CSS;
    root.appendChild(s);
  }

  var bridge = window.YouTubePlayerBridge;
  var watch = window.AypWatch;
  var video = null;
  var adShowing = false;
  var started = false;
  var autoplayKicked = false;
  var lastState = '';
  var pendingRate = 0;
  var lastTimeSentAt = 0;
  var lastDuration = 0;
  // m.youtube.com autoplays muted when there is no user gesture (it shows a "tap to unmute" button,
  // which the CSS above hides). Keep sound on unless the app itself asked to mute.
  var appMuted = false;
  // Captions are off unless the app turns them on.
  var ccEnabled = false;
  var ccUnloadedFor = '';

  function applyCaptions() {
    var root = document.head || document.documentElement;
    if (!root) return;
    var s = document.getElementById('__ayp_cc');
    if (!s) {
      s = document.createElement('style');
      s.id = '__ayp_cc';
      root.appendChild(s);
    }
    var css = ccEnabled ? '' : CC_OFF_CSS;
    if (s.textContent !== css) s.textContent = css;
    if (ccEnabled || !video) return;
    var player = document.getElementById('movie_player');
    if (!player) return;
    var key = (video.currentSrc || '') + '|' + location.search;
    if (key === ccUnloadedFor) return;
    ccUnloadedFor = key;
    try { player.setOption && player.setOption('captions', 'track', {}); } catch (e) {}
    try { player.unloadModule && player.unloadModule('captions'); } catch (e) {}
  }
  var lastUnmuteAt = 0;

  function presetVolume() {
    try {
      var now = Date.now();
      var data = JSON.stringify({ volume: 100, muted: false });
      var entry = JSON.stringify({ data: data, expiration: now + 2592000000, creation: now });
      localStorage.setItem('yt-player-volume', entry);
      sessionStorage.setItem('yt-player-volume', JSON.stringify({ data: data, creation: now }));
    } catch (e) {}
  }
  presetVolume();

  function ensureSound() {
    if (appMuted || !video) return;
    var player = document.getElementById('movie_player');
    var playerMuted = false;
    try { playerMuted = !!(player && player.isMuted && player.isMuted()); } catch (e) {}
    if (!video.muted && !playerMuted && video.volume > 0) return;
    var now = Date.now();
    if (now - lastUnmuteAt < 500) return;
    lastUnmuteAt = now;
    try { if (player && player.unMute) player.unMute(); } catch (e) {}
    try { if (player && player.setVolume) player.setVolume(100); } catch (e) {}
    try { video.muted = false; if (video.volume === 0) video.volume = 1; } catch (e) {}
  }

  function sendDuration(d) {
    if (!isFinite(d) || d <= 0 || Math.abs(d - lastDuration) < 0.5) return;
    lastDuration = d;
    call('sendVideoDuration', d);
  }

  function call(fn, arg) {
    try { if (bridge && bridge[fn]) bridge[fn](String(arg)); } catch (e) {}
  }

  function state(s) {
    if (s === lastState) return;
    lastState = s;
    call('sendStateChange', s);
  }

  function isAd() {
    return !!document.querySelector('#movie_player.ad-showing, #movie_player.ad-interrupting');
  }

  function hasErrorScreen() {
    return !!document.querySelector(
      'ytm-player-error-message-renderer, .player-error-message-container, #movie_player .ytp-error'
    );
  }

  function attach(v) {
    video = v;
    v.addEventListener('volumechange', function () { ensureSound(); });
    if (!isAd() && !v.paused && v.readyState >= 3) state('PLAYING');
    v.addEventListener('playing', function () {
      if (adShowing) return;
      state('PLAYING');
      if (pendingRate) { try { v.playbackRate = pendingRate; } catch (e) {} }
    });
    v.addEventListener('pause', function () { if (!adShowing && !v.ended) state('PAUSED'); });
    v.addEventListener('waiting', function () { if (!adShowing) state('BUFFERING'); });
    v.addEventListener('ended', function () { if (!adShowing) state('ENDED'); });
    v.addEventListener('durationchange', function () { if (!adShowing) sendDuration(v.duration); });
    v.addEventListener('timeupdate', function () {
      if (adShowing) return;
      var now = Date.now();
      if (now - lastTimeSentAt < 200) return;
      lastTimeSentAt = now;
      call('sendVideoCurrentTime', v.currentTime);
      if (isFinite(v.duration) && v.duration > 0) {
        sendDuration(v.duration);
        try {
          if (v.buffered.length) call('sendVideoLoadedFraction', v.buffered.end(v.buffered.length - 1) / v.duration);
        } catch (e) {}
      }
      if (!started && v.currentTime > 0.3 && !v.paused) {
        started = true;
        try { watch && watch.onStarted(); } catch (e) {}
      }
    });
  }

  function tick() {
    addStyle();
    var v = document.querySelector('#movie_player video.html5-main-video') || document.querySelector('video');
    if (v && v !== video) attach(v);
    if (video && !video.paused) ensureSound();
    applyCaptions();

    var ad = isAd();
    if (ad !== adShowing) {
      adShowing = ad;
      try { watch && watch.onAd(ad); } catch (e) {}
      if (ad) state('BUFFERING');
      else if (video && !video.paused) state('PLAYING');
    }

    if (!started && hasErrorScreen()) {
      try { watch && watch.onFailed('error_screen'); } catch (e) {}
    }

    // The page usually autoplays; nudge it once if it did not.
    if (video && !autoplayKicked && video.readyState >= 2) {
      autoplayKicked = true;
      if (video.paused && !video.ended) { try { video.play(); } catch (e) {} }
    }
  }

  setInterval(tick, 250);

  // JAVA -> WEB (same names the iframe page exposes, under window.__ayp)
  window.__ayp = {
    playVideo: function () { if (video) { try { video.play(); } catch (e) {} } },
    pauseVideo: function () { if (video) video.pause(); },
    seekTo: function (s) { if (video && !adShowing) video.currentTime = s; },
    mute: function () { appMuted = true; if (video) video.muted = true; },
    unMute: function () { appMuted = false; ensureSound(); },
    setVolume: function (p) { if (video) video.volume = Math.max(0, Math.min(1, p / 100)); },
    getMuteValue: function (id) {
      try { window.YouTubePlayerCallbacks.sendBooleanValue(id, appMuted); } catch (e) {}
    },
    setPlaybackRate: function (r) {
      pendingRate = r;
      if (video && !adShowing) { try { video.playbackRate = r; } catch (e) {} }
    },
    setPlaybackQuality: function () {},
    setClosedCaptionsEnabled: function (enabled) {
      ccEnabled = !!enabled;
      ccUnloadedFor = '';
      applyCaptions();
      if (ccEnabled) {
        var player = document.getElementById('movie_player');
        try { player && player.loadModule && player.loadModule('captions'); } catch (e) {}
      }
    },
    nextVideo: function () {},
    previousVideo: function () {},
    playVideoAt: function () {},
    setLoop: function () {},
    setShuffle: function () {}
  };
})();
