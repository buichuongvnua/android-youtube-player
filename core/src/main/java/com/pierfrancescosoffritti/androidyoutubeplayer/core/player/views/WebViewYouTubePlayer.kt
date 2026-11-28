package com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.ViewGroup
import androidx.annotation.GuardedBy
import androidx.annotation.VisibleForTesting
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.pierfrancescosoffritti.androidyoutubeplayer.R
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.BooleanProvider
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.VolumeBoost
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayerBridge
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayerCallbacks
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.EmbedFallbackListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.FullscreenListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.YouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.toFloat
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader


private class YouTubePlayerImpl(
  private val webView: WebView,
  private val callbacks: YouTubePlayerCallbacks
) : YouTubePlayer {
  private val mainThread: Handler = Handler(Looper.getMainLooper())

  private val lock = Any()
  @GuardedBy("lock")
  private val listeners = mutableSetOf<YouTubePlayerListener>()

  override fun loadVideo(videoId: String, startSeconds: Float) {
    onLoadRequested(videoId, startSeconds)
    webView.invoke("loadVideo", videoId, startSeconds)
  }
  override fun cueVideo(videoId: String, startSeconds: Float) {
    onLoadRequested(videoId, startSeconds)
    webView.invoke("cueVideo", videoId, startSeconds)
  }

  /** A new video leaves the watch-page fallback (if any) and resets its one-try budget. */
  private fun onLoadRequested(videoId: String, startSeconds: Float) {
    mainThread.post { (webView as? WebViewYouTubePlayer)?.onLoadRequested(videoId, startSeconds) }
  }
  override fun play() = webView.invoke("playVideo")
  override fun pause() = webView.invoke("pauseVideo")
  override fun nextVideo() = webView.invoke("nextVideo")
  override fun previousVideo() = webView.invoke("previousVideo")
  override fun playVideoAt(index: Int) = webView.invoke("playVideoAt", index)
  override fun setLoop(loop: Boolean) = webView.invoke("setLoop", loop)
  override fun setShuffle(shuffle: Boolean) = webView.invoke("setShuffle", shuffle)
  override fun mute() = webView.invoke("mute")
  override fun unMute() = webView.invoke("unMute")
  override fun isMutedAsync(callback: BooleanProvider) {
    val requestId = callbacks.registerBooleanCallback(callback)
    webView.invoke("getMuteValue", requestId)
  }
  override fun setVolume(volumePercent: Int) {
    require(volumePercent in 0..100) { "Volume must be between 0 and 100" }
    webView.invoke("setVolume", volumePercent)
  }
  override fun seekTo(time: Float) = webView.invoke("seekTo", time)
  override fun setPlaybackRate(playbackRate: PlayerConstants.PlaybackRate) = webView.invoke("setPlaybackRate", playbackRate.toFloat())
  override fun setPlaybackQuality(quality: String) = webView.invoke("setPlaybackQuality", quality)
  override fun setClosedCaptionsEnabled(enabled: Boolean) = webView.invoke("setClosedCaptionsEnabled", enabled)
  override fun setVolumeBoost(percent: Int) =
    webView.invoke("setVolumeBoost", percent.coerceIn(VolumeBoost.LEVELS.first(), VolumeBoost.LEVELS.last()))
  override fun addListener(listener: YouTubePlayerListener) = synchronized(lock) { listeners.add(listener) }
  override fun removeListener(listener: YouTubePlayerListener) = synchronized(lock) { listeners.remove(listener) }

  fun getListeners(): Collection<YouTubePlayerListener> = synchronized(lock) { listeners.toList() }

  fun release() {
    synchronized(lock) { listeners.clear() }
    mainThread.removeCallbacksAndMessages(null)
  }

  private fun WebView.invoke(function: String, vararg args: Any) {
    val stringArgs = args.map {
      if (it is String) {
        "'$it'"
      }
      else {
        it.toString()
      }
    }
    val call = "$function(${stringArgs.joinToString(",")})"
    mainThread.post {
      // While the watch-page fallback is up, player calls go to it instead of the iframe.
      val routed = function != "loadVideo" && function != "cueVideo" &&
        (this as? WebViewYouTubePlayer)?.dispatchToFallback(call) == true
      if (!routed) loadUrl("javascript:$call")
    }
  }
}

internal object FakeWebViewYouTubeListener : FullscreenListener {
  override fun onEnterFullscreen(fullscreenView: View, exitFullscreen: () -> Unit) {}
  override fun onExitFullscreen() {}
}

/**
 * WebView implementation of [YouTubePlayer]. The player runs inside the WebView, using the IFrame Player API.
 */
internal class WebViewYouTubePlayer constructor(
  context: Context,
  private val listener: FullscreenListener,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0
) : WebView(context, attrs, defStyleAttr), YouTubePlayerBridge.YouTubePlayerBridgeCallbacks {

  /** Constructor used by tools */
  constructor(context: Context) : this(context, FakeWebViewYouTubeListener)

  private val youTubePlayerCallbacks = YouTubePlayerCallbacks()
  private val _youTubePlayer = YouTubePlayerImpl(this, youTubePlayerCallbacks)
  internal val youtubePlayer: YouTubePlayer get() = _youTubePlayer

  private lateinit var youTubePlayerInitListener: (YouTubePlayer) -> Unit

  internal var isBackgroundPlaybackEnabled = false

  private val youTubePlayerBridge = YouTubePlayerBridge(this)

  private val watchPageFallback = WatchPageFallback(this, youTubePlayerBridge, youTubePlayerCallbacks) { error ->
    _youTubePlayer.getListeners().forEach { it.onError(_youTubePlayer, error) }
  }

  /** See [WatchPageFallback]. Off by default. */
  internal fun setEmbedFallback(enabled: Boolean, timeoutMs: Long, listener: EmbedFallbackListener?) {
    watchPageFallback.enabled = enabled
    watchPageFallback.timeoutMs = timeoutMs.coerceIn(5_000L, 60_000L)
    watchPageFallback.listener = listener
  }

  internal fun onLoadRequested(videoId: String, startSeconds: Float) =
    watchPageFallback.onLoadRequested(videoId, startSeconds)

  internal fun dispatchToFallback(call: String): Boolean = watchPageFallback.dispatch(call)

  override fun interceptError(error: PlayerConstants.PlayerError): Boolean = watchPageFallback.maybeHandle(error)

  internal fun initialize(initListener: (YouTubePlayer) -> Unit, playerOptions: IFramePlayerOptions?, videoId: String?) {
    youTubePlayerInitListener = initListener
    if (videoId != null) watchPageFallback.onLoadRequested(videoId, 0f)
    initWebView(playerOptions ?: IFramePlayerOptions.getDefault(context), videoId)
  }

  override val listeners: Collection<YouTubePlayerListener> get() = _youTubePlayer.getListeners()
  override fun getInstance(): YouTubePlayer = _youTubePlayer
  override fun onYouTubeIFrameAPIReady() = youTubePlayerInitListener(_youTubePlayer)
  fun addListener(listener: YouTubePlayerListener) = _youTubePlayer.addListener(listener)
  fun removeListener(listener: YouTubePlayerListener) = _youTubePlayer.removeListener(listener)

  /** See [YouTubePlayerView.setOnRendererGoneListener]. */
  internal var onRendererGone: (() -> Unit)? = null
  private var isDestroyed = false

  override fun destroy() {
    // Also destroyed when the renderer dies, and then again when the host releases the view.
    if (isDestroyed) return
    isDestroyed = true
    watchPageFallback.close()
    _youTubePlayer.release()
    super.destroy()
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun initWebView(playerOptions: IFramePlayerOptions, videoId: String?) {
    settings.apply {
      javaScriptEnabled = true
      mediaPlaybackRequiresUserGesture = false
      cacheMode = WebSettings.LOAD_DEFAULT
    }

    addJavascriptInterface(youTubePlayerBridge, "YouTubePlayerBridge")
    addJavascriptInterface(youTubePlayerCallbacks, "YouTubePlayerCallbacks")

    val htmlPage = readHTMLFromUTF8File(resources.openRawResource(R.raw.ayp_youtube_player))
      .replace("<<injectedVideoId>>", if (videoId != null) { "'$videoId'" } else { "undefined" })
      .replace("<<injectedPlayerVars>>", playerOptions.toString())

    // must be registered before the page is loaded
    injectFrameScripts()
    loadDataWithBaseURL(playerOptions.getOrigin(), htmlPage, "text/html", "utf-8", null)

    webViewClient = object : WebViewClient() {
      override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        // The host goes first, so it can note what was playing before the pause below.
        onRendererGone?.invoke()
        _youTubePlayer.getListeners().forEach { it.onStateChange(_youTubePlayer, PlayerConstants.PlayerState.PAUSED) }
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        return true
      }
    }

    webChromeClient = object : WebChromeClient() {

      override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        super.onShowCustomView(view, callback)
        listener.onEnterFullscreen(view) { callback.onCustomViewHidden() }
      }

      override fun onHideCustomView() {
        super.onHideCustomView()
        listener.onExitFullscreen()
      }

      override fun getDefaultVideoPoster(): Bitmap? {
        val result = super.getDefaultVideoPoster()
        // if the video's thumbnail is not in memory, show a black screen
        return result ?: Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565)
      }
    }
  }

  private var areFrameScriptsInjected = false

  /** Scripts for what only works from inside the YouTube frame: quality and volume boost. */
  private fun injectFrameScripts() {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    // The player can be initialized again (e.g. after the network returns); a script registered
    // twice would run twice in each frame, and only one copy can take over the video's sound.
    if (areFrameScriptsInjected) return
    areFrameScriptsInjected = true

    listOf(R.raw.ayp_quality_frame, R.raw.ayp_volume_frame).forEach { script ->
      WebViewCompat.addDocumentStartJavaScript(
        this,
        readHTMLFromUTF8File(resources.openRawResource(script)),
        setOf("https://www.youtube.com", "https://www.youtube-nocookie.com")
      )
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    // A player created while the app is in background (replacing a dead one) must count as visible
    // too, or YouTube does not start playing.
    if (isBackgroundPlaybackEnabled && windowVisibility != View.VISIBLE) {
      super.onWindowVisibilityChanged(View.VISIBLE)
    }
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    if (isBackgroundPlaybackEnabled && (visibility == View.GONE || visibility == View.INVISIBLE)) {
      return
    }

    super.onWindowVisibilityChanged(visibility)
  }
}

@VisibleForTesting
internal fun readHTMLFromUTF8File(inputStream: InputStream): String {
  inputStream.use { stream ->
    BufferedReader(InputStreamReader(stream, "utf-8")).use { bufferedReader ->
      try {
        return bufferedReader.readLines().joinToString("\n")
      } catch (_: Exception) {
        throw RuntimeException("Can't parse HTML file.")
      }
    }
  }
}
