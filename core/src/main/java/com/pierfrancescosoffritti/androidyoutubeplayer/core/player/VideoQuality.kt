package com.pierfrancescosoffritti.androidyoutubeplayer.core.player

/**
 * A quality level the current video can be played at.
 * @param key value accepted by [YouTubePlayer.setPlaybackQuality], eg: "hd720".
 * @param label human readable name provided by the player, eg: "720p60".
 */
data class VideoQuality(val key: String, val label: String)
