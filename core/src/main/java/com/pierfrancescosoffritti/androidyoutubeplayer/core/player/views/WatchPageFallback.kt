package com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.pierfrancescosoffritti.androidyoutubeplayer.R
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayerBridge
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayerCallbacks
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.EmbedFallbackListener

/**
 * One-time fallback for videos whose owner disabled embedding: opens YouTube's mobile watch page
 * in a second WebView stacked right above the iframe player (below any custom UI). The page's
 * `<video>` is driven through the same function names and reports through the same
 * [YouTubePlayerBridge], so the app's [com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer]
 * and its listeners keep working unchanged. YouTube's ads on that page are left as they are.
 *
 * The next loadVideo / cueVideo closes it and goes back to the iframe player.
 */
internal class WatchPageFallback(
  private val host: WebViewYouTubePlayer,
  private val bridge: YouTubePlayerBridge,
  private val callbacks: YouTubePlayerCallbacks,
  private val deliverError: (PlayerConstants.PlayerError) -> Unit
) {
  var enabled = false
  var timeoutMs = DEFAULT_TIMEOUT_MS
  var listener: EmbedFallbackListener? = null

  private val main = Handler(Looper.getMainLooper())
  private var webView: WebView? = null
  private var session = 0
  private var currentVideoId: String? = null
  private var startSeconds = 0f
  private var triedForCurrent = false
  private var pendingError: PlayerConstants.PlayerError? = null
  private var startedAt = 0L
  private var succeeded = false
  private var adShowing = false
  private val timeout = Runnable { if (adShowing) scheduleTimeout() else fail("timeout") }

  val isActive: Boolean get() = webView != null

  /** Called on the main thread for every loadVideo / cueVideo (and the initial video id). */
  fun onLoadRequested(videoId: String, start: Float) {
    close()
    currentVideoId = videoId
    startSeconds = start
    triedForCurrent = false
  }

  /** @return true when the error was taken over by the fallback (do not report it yet). */
  fun maybeHandle(error: PlayerConstants.PlayerError): Boolean {
    if (!enabled || isActive || triedForCurrent || error !in EMBED_ERRORS) return false
    val videoId = currentVideoId ?: return false
    val parent = host.parent as? ViewGroup ?: return false
    triedForCurrent = true
    start(parent, videoId, error)
    return true
  }

  /** Routes a player call (e.g. `seekTo(12.0)`) to the watch page. @return false when inactive. */
  fun dispatch(call: String): Boolean {
    val wv = webView ?: return false
    wv.evaluateJavascript("window.__ayp&&window.__ayp.$call", null)
    return true
  }

  fun close() {
    main.removeCallbacks(timeout)
    session++
    val wv = webView ?: return
    webView = null
    if (adShowing) {
      adShowing = false
      listener?.onFallbackAdShowing(false)
    }
    (wv.parent as? ViewGroup)?.removeView(wv)
    wv.stopLoading()
    wv.loadUrl("about:blank")
    wv.destroy()
  }

  @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
  private fun start(parent: ViewGroup, videoId: String, error: PlayerConstants.PlayerError) {
    val mySession = ++session
    pendingError = error
    succeeded = false
    adShowing = false
    startedAt = SystemClock.elapsedRealtime()
    listener?.onFallbackStart(videoId, error)

    val script = readHTMLFromUTF8File(host.resources.openRawResource(R.raw.ayp_watch_page))
    val wv = WatchWebView(host.context) { host.isBackgroundPlaybackEnabled }
    wv.setBackgroundColor(Color.BLACK)
    wv.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      mediaPlaybackRequiresUserGesture = false
      cacheMode = WebSettings.LOAD_DEFAULT
    }
    wv.addJavascriptInterface(bridge, "YouTubePlayerBridge")
    wv.addJavascriptInterface(callbacks, "YouTubePlayerCallbacks")
    wv.addJavascriptInterface(JsEvents(mySession), "AypWatch")
    val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    if (documentStart) WebViewCompat.addDocumentStartJavaScript(wv, script, setOf(WATCH_ORIGIN))

    wv.webViewClient = object : WebViewClient() {
      override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        val host = url.host.orEmpty()
        val allowed = (url.scheme == "https" || url.scheme == "http") &&
          (host.endsWith("youtube.com") || host.endsWith("google.com"))
        return !allowed // block intent:// / app links and anything off YouTube
      }

      override fun onPageFinished(view: WebView, url: String?) {
        // Old WebViews without document-start scripts; the script guards against double runs.
        if (!documentStart) view.evaluateJavascript(script, null)
      }

      override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        if (mySession == session) fail("render_gone")
        return true
      }
    }

    webView = wv
    parent.addView(
      wv,
      parent.indexOfChild(host) + 1,
      ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    )
    val start = startSeconds.toInt()
    wv.loadUrl("$WATCH_ORIGIN/watch?v=${Uri.encode(videoId)}" + if (start > 0) "&t=${start}s" else "")
    scheduleTimeout()
  }

  private fun scheduleTimeout() {
    main.removeCallbacks(timeout)
    main.postDelayed(timeout, timeoutMs)
  }

  private fun onStarted() {
    if (succeeded) return
    succeeded = true
    main.removeCallbacks(timeout)
    listener?.onFallbackResult(currentVideoId.orEmpty(), true, "ok", elapsed())
  }

  private fun onAd(showing: Boolean) {
    if (showing == adShowing) return
    adShowing = showing
    listener?.onFallbackAdShowing(showing)
    if (!succeeded) {
      if (showing) main.removeCallbacks(timeout) else scheduleTimeout()
    }
  }

  private fun fail(reason: String) {
    if (succeeded || !isActive) return
    val error = pendingError ?: PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER
    listener?.onFallbackResult(currentVideoId.orEmpty(), false, reason, elapsed())
    close()
    deliverError(error)
  }

  private fun elapsed() = SystemClock.elapsedRealtime() - startedAt

  private inner class JsEvents(private val mySession: Int) {
    @JavascriptInterface
    fun onStarted() = post { this@WatchPageFallback.onStarted() }

    @JavascriptInterface
    fun onAd(showing: Boolean) = post { this@WatchPageFallback.onAd(showing) }

    @JavascriptInterface
    fun onFailed(reason: String) = post { fail(reason.take(40)) }

    private fun post(block: () -> Unit) {
      main.post { if (mySession == session) block() }
    }
  }

  private class WatchWebView(
    context: Context,
    private val backgroundPlayback: () -> Boolean
  ) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
      if (backgroundPlayback() && (visibility == View.GONE || visibility == View.INVISIBLE)) return
      super.onWindowVisibilityChanged(visibility)
    }
  }

  companion object {
    const val DEFAULT_TIMEOUT_MS = 15_000L
    private const val WATCH_ORIGIN = "https://m.youtube.com"
    private val EMBED_ERRORS = setOf(
      PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER,
      PlayerConstants.PlayerError.REQUEST_MISSING_HTTP_REFERER
    )
  }
}
