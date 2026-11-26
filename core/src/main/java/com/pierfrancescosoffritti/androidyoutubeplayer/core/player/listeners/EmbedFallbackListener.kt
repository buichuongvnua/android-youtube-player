package com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners

import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants

/**
 * Events of the one-time watch-page fallback used when a video refuses to play in the embedded
 * player (errors 101 / 150 / 153). While the fallback runs, the original error is held back; it is
 * delivered to [YouTubePlayerListener.onError] only if the fallback fails too.
 */
interface EmbedFallbackListener {
  fun onFallbackStart(videoId: String, error: PlayerConstants.PlayerError) {}

  /** [reason]: "ok" on success, otherwise why it failed (timeout, error_screen, ...). */
  fun onFallbackResult(videoId: String, success: Boolean, reason: String, elapsedMs: Long) {}

  /** YouTube is showing one of its own ads on the watch page; keep app controls out of its way. */
  fun onFallbackAdShowing(showing: Boolean) {}
}
