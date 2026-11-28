package com.pierfrancescosoffritti.androidyoutubeplayer.core.player

import androidx.webkit.WebViewFeature

/** Volume above the 100% the YouTube player allows, see [YouTubePlayer.setVolumeBoost]. */
object VolumeBoost {
  val LEVELS = listOf(100, 150, 200, 250, 300)

  /** It needs a script inside the YouTube frame, which old WebViews cannot run. */
  fun isSupported(): Boolean =
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
}
