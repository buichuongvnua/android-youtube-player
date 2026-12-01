package com.pierfrancescosoffritti.androidyoutubeplayer.core.customui

import android.content.Intent
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.pierfrancescosoffritti.androidyoutubeplayer.core.customui.menu.YouTubePlayerMenu
import com.pierfrancescosoffritti.androidyoutubeplayer.core.customui.menu.defaultMenu.DefaultYouTubePlayerMenu
import com.pierfrancescosoffritti.androidyoutubeplayer.core.customui.utils.FadeViewHelper
import com.pierfrancescosoffritti.androidyoutubeplayer.core.customui.views.YouTubePlayerSeekBar
import com.pierfrancescosoffritti.androidyoutubeplayer.core.customui.views.YouTubePlayerSeekBarListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView

open class DefaultPlayerUiController(
  private val youTubePlayerView: YouTubePlayerView,
  private val youTubePlayer: YouTubePlayer
) : PlayerUiController {

  private companion object {
    const val SEEK_STEP_SECONDS = 10
    /** Double taps closer together than this add up in the on-screen label. */
    const val SEEK_REPEAT_WINDOW_MS = 1_200L
    /** How long a seek the player has not reported yet is still taken as the current position. */
    const val PENDING_SEEK_TIMEOUT_MS = 5_000L
    const val FEEDBACK_DURATION_MS = 800L
    /** How long YouTube keeps its own title, logo and "more videos" on the video after it starts playing. */
    const val YOUTUBE_CHROME_AFTER_PLAY_MS = 6_000L
    /** A video still not started after this long will not start by itself: the play button shows. */
    const val STUCK_UNSTARTED_MS = 8_000L
  }

  val rootView: View = View.inflate(youTubePlayerView.context, R.layout.ayp_default_player_ui, null)

  private var youTubePlayerMenu: YouTubePlayerMenu = DefaultYouTubePlayerMenu(
    youTubePlayerView.context
  )

  /**
   * View used for for intercepting clicks and for drawing a black background.
   * Could have used controlsContainer, but in this way I'm able to hide all the control at once by hiding controlsContainer
   */
  private val panel: View = rootView.findViewById(R.id.panel)

  private val controlsContainer: View = rootView.findViewById(R.id.controls_container)
  private val extraViewsContainer: LinearLayout = rootView.findViewById(R.id.extra_views_container)
  private val qualityButton: TextView = rootView.findViewById(R.id.quality_button)
  private val speedButton: TextView = rootView.findViewById(R.id.speed_button)
  private val ccButton: ImageView = rootView.findViewById(R.id.cc_button)
  private val settingsButton: ImageView = rootView.findViewById(R.id.settings_button)

  private val videoTitle: TextView = rootView.findViewById(R.id.video_title)
  private val liveVideoIndicator: TextView = rootView.findViewById(R.id.live_video_indicator)

  private val progressBar: ProgressBar = rootView.findViewById(R.id.progress)
  private val playPauseButton: ImageView = rootView.findViewById(R.id.play_pause_button)
  private val youTubeButton: ImageView = rootView.findViewById(R.id.youtube_button)
  private val fullscreenButton: ImageView = rootView.findViewById(R.id.fullscreen_button)

  private val customActionLeft: ImageView = rootView.findViewById(R.id.custom_action_left_button)
  private val customActionRight: ImageView = rootView.findViewById(R.id.custom_action_right_button)
  private val arrowDownButton: ImageView = rootView.findViewById(R.id.arrow_down_button)
  private val lockButton: ImageView = rootView.findViewById(R.id.lock_button)
  private val moreVideoContainer: LinearLayout = rootView.findViewById(R.id.more_video_container)
  private val playlistButton: ImageView = rootView.findViewById(R.id.playlist_button)
  private val moreVideoButton: ImageView = rootView.findViewById(R.id.more_video_button)
  private val bottomActionsRow: View = rootView.findViewById(R.id.bottom_actions_row)

  private val rewindFeedback: LinearLayout = rootView.findViewById(R.id.rewind_feedback_container)
  private val forwardFeedback: LinearLayout = rootView.findViewById(R.id.forward_feedback_container)
  private val rewindFeedbackText: TextView = rootView.findViewById(R.id.rewind_feedback_text)
  private val forwardFeedbackText: TextView = rootView.findViewById(R.id.forward_feedback_text)
  private val hideRewindFeedback = Runnable { fadeOutFeedback(rewindFeedback) }
  private val hideForwardFeedback = Runnable { fadeOutFeedback(forwardFeedback) }
  private val holdSpeedIndicator: View = rootView.findViewById(R.id.hold_speed_indicator)
  private val volumeBoostButton: TextView = rootView.findViewById(R.id.volume_boost_button)

  private val youtubePlayerSeekBar: YouTubePlayerSeekBar =
    rootView.findViewById(R.id.youtube_player_seekbar)
  private val fadeControlsContainer: FadeViewHelper = FadeViewHelper(controlsContainer)

  // Volume/Brightness overlay views
  private val vbOverlay: View = rootView.findViewById(R.id.volume_brightness_overlay)
  private val vbOverlayIcon: ImageView = rootView.findViewById(R.id.vb_overlay_icon)
  private val vbOverlayProgress: ProgressBar = rootView.findViewById(R.id.vb_overlay_progress)
  private val vbOverlayText: TextView = rootView.findViewById(R.id.vb_overlay_text)

  // Volume/Brightness state
  private val audioManager = youTubePlayerView.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
  private var volumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
  private var brightnessLevel: Float = run {
    val activity = findActivity(youTubePlayerView.context)
    val currentBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
    if (currentBrightness < 0) {
      try {
        Settings.System.getInt(youTubePlayerView.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
          .toFloat() / 255f
      } catch (e: Exception) { 0.5f }
    } else { currentBrightness }
  }
  private var isFullscreenMode = false
  private val hideOverlayHandler = Handler(Looper.getMainLooper())
  private val hideOverlayRunnable = Runnable { vbOverlay.visibility = View.GONE }

  private var onFullscreenButtonListener: View.OnClickListener
  private var onMenuButtonClickListener: View.OnClickListener
  private var onArrowDownButtonClickListener: View.OnClickListener
  private var onLikeButtonClickListener: View.OnClickListener? = null
  private var onDislikeButtonClickListener: View.OnClickListener? = null
  private var onSaveButtonClickListener: View.OnClickListener? = null
  private var onShareButtonClickListener: View.OnClickListener? = null
  private var onMoreVideoButtonClickListener: View.OnClickListener? = null
  private var onCcButtonClickListener: View.OnClickListener? = null
  private var onSettingsButtonClickListener: View.OnClickListener? = null
  private var onQualityButtonClickListener: View.OnClickListener? = null
  private var onSpeedButtonClickListener: View.OnClickListener? = null

  private var isLiveVideo = false
  private var isPlaying = false
  private var showBottomActions = false
  private var isPlayPauseButtonEnabled = true
  private var isCustomActionLeftEnabled = false
  private var isCustomActionRightEnabled = false

  private var isMatchParent = false

  var isLocked = false

  private var currentSecond: Float = 0f
  private var videoDuration: Float = 0f
  private var isVideoPlaying = false

  private var pendingSeekSecond: Float? = null
  private var lastDoubleTapSeekAt = 0L
  private var seekDirection = 0
  private var seekedSeconds = 0

  private var holdSpeedListener: ((Boolean) -> Boolean)? = null
  private var isHoldingSpeed = false
  private var onVolumeBoostButtonClickListener: View.OnClickListener? = null

  /**
   * YouTube draws its own title, channel, logo and "more videos" on the video whenever it is not
   * playing, and for a few seconds after it starts. Meanwhile only the back and fullscreen buttons
   * (and play when it is stopped) are shown, so ours do not lie on top of it; a tap shows them all.
   */
  var isCompactWhileYouTubeChrome = true
    set(value) {
      field = value
      updateCompact()
    }
  private var youTubeState = PlayerConstants.PlayerState.UNKNOWN
  private var isYouTubeChromeShown = true
  private var isRevealedByUser = false
  private var isCompact = false
  private val hiddenByCompact = HashMap<View, BooleanArray>()
  private val hideYouTubeChrome = Runnable {
    isYouTubeChromeShown = false
    isRevealedByUser = false
    updateCompact()
  }

  private fun onYouTubeChromeState(state: PlayerConstants.PlayerState) {
    if (state == youTubeState) return
    youTubeState = state
    rootView.removeCallbacks(hideYouTubeChrome)
    isYouTubeChromeShown = true
    if (state == PlayerConstants.PlayerState.PLAYING) rootView.postDelayed(hideYouTubeChrome, YOUTUBE_CHROME_AFTER_PLAY_MS)
    // Every change (pause, play, a seek by dragging or double tap) brings YouTube's overlay back:
    // what the user opened closes with it.
    isRevealedByUser = false
    updateCompact()
  }

  private fun updateCompact() {
    isCompact = isCompactWhileYouTubeChrome && isYouTubeChromeShown && !isRevealedByUser
    val keep = mutableSetOf<View>(arrowDownButton, fullscreenButton, progressBar, lockButton, rewindFeedback, forwardFeedback)
    if (youTubeState != PlayerConstants.PlayerState.PLAYING) keep += playPauseButton
    applyCompact(controlsContainer as android.view.ViewGroup, keep)
  }

  private fun applyCompact(group: android.view.ViewGroup, keep: Set<View>) {
    for (i in 0 until group.childCount) {
      val child = group.getChildAt(i)
      when {
        child in keep -> setHiddenByCompact(child, false)
        child is android.view.ViewGroup && keep.any { it.isDescendantOf(child) } -> {
          setHiddenByCompact(child, false)
          applyCompact(child, keep)
        }
        else -> setHiddenByCompact(child, isCompact)
      }
    }
  }

  private fun View.isDescendantOf(group: android.view.ViewGroup): Boolean {
    var parent = parent
    while (parent != null) {
      if (parent === group) return true
      parent = parent.parent
    }
    return false
  }

  /** Hidden by alpha, not visibility, which the app sets itself; it takes no touches meanwhile. */
  private fun setHiddenByCompact(view: View, hidden: Boolean) {
    if (hidden == (view in hiddenByCompact)) return
    view.animate().cancel()
    view.animate().alpha(if (hidden) 0f else 1f).setDuration(200).setListener(null).start()
    setTouchable(view, !hidden)
    if (hidden) hiddenByCompact[view] = BooleanArray(0) else hiddenByCompact.remove(view)
  }

  private val touchState = HashMap<View, BooleanArray>()

  private fun setTouchable(view: View, touchable: Boolean) {
    if (touchable) {
      touchState.remove(view)?.let {
        view.isEnabled = it[0]
        view.isClickable = it[1]
        view.isLongClickable = it[2]
      }
    } else if (view !in touchState) {
      touchState[view] = booleanArrayOf(view.isEnabled, view.isClickable, view.isLongClickable)
      view.isEnabled = false
      view.isClickable = false
      view.isLongClickable = false
    }
    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) setTouchable(view.getChildAt(i), touchable)
  }

  private val showPlayWhenStuck = Runnable {
    progressBar.visibility = View.GONE
    if (isPlayPauseButtonEnabled) playPauseButton.visibility = View.VISIBLE
  }

  private val youTubePlayerStateListener = object : AbstractYouTubePlayerListener() {
    override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
      rootView.removeCallbacks(showPlayWhenStuck)
      onYouTubeChromeState(state)
      updateState(state)
      isVideoPlaying = state === PlayerConstants.PlayerState.PLAYING

      if (state === PlayerConstants.PlayerState.PLAYING || state === PlayerConstants.PlayerState.PAUSED || state === PlayerConstants.PlayerState.VIDEO_CUED) {
        panel.setBackgroundColor(ContextCompat.getColor(panel.context, android.R.color.transparent))
        progressBar.visibility = View.GONE

        if (isPlayPauseButtonEnabled) playPauseButton.visibility = View.VISIBLE
        if (isCustomActionLeftEnabled) customActionLeft.visibility = View.VISIBLE
        if (isCustomActionRightEnabled) customActionRight.visibility = View.VISIBLE

        updatePlayPauseButtonIcon(state === PlayerConstants.PlayerState.PLAYING)

      } else {
        updatePlayPauseButtonIcon(false)

        if (state === PlayerConstants.PlayerState.BUFFERING) {
          progressBar.visibility = View.VISIBLE
          panel.setBackgroundColor(
            ContextCompat.getColor(
              panel.context,
              android.R.color.transparent
            )
          )
          if (isPlayPauseButtonEnabled) playPauseButton.visibility = View.INVISIBLE

          customActionLeft.visibility = View.GONE
          customActionRight.visibility = View.GONE
        }

        // A video that is loading starts here: a spinner says so, not a play button on black.
        // Only if it never starts (autoplay refused) does the play button come.
        if (state === PlayerConstants.PlayerState.UNSTARTED) {
          progressBar.visibility = View.VISIBLE
          if (isPlayPauseButtonEnabled) playPauseButton.visibility = View.INVISIBLE
          rootView.postDelayed(showPlayWhenStuck, STUCK_UNSTARTED_MS)
        }
      }
    }

    override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
      videoDuration = duration
    }

    override fun onVideoId(youTubePlayer: YouTubePlayer, videoId: String) {
      isYouTubeChromeShown = true
      isRevealedByUser = false
      updateCompact()
      pendingSeekSecond = null
      videoDuration = 0f
      youTubeButton.setOnClickListener {
        val intent = Intent(
          Intent.ACTION_VIEW,
          Uri.parse("https://www.youtube.com/watch?v=" + videoId + "#t=" + youtubePlayerSeekBar.seekBar.progress)
        )
        try {
          youTubeButton.context.startActivity(intent)
        } catch (e: Exception) {
          Log.e(javaClass.simpleName, e.message ?: "Can't open url to YouTube")
        }
      }
    }

    override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
      currentSecond = second
      pendingSeekSecond?.let { if (kotlin.math.abs(second - it) < 1.5f) pendingSeekSecond = null }
    }
  }

  init {
    onFullscreenButtonListener = View.OnClickListener {
      isMatchParent = !isMatchParent
      when (isMatchParent) {
        true -> youTubePlayerView.matchParent()
        false -> youTubePlayerView.wrapContent()
      }
    }

    onMenuButtonClickListener = View.OnClickListener { }
    onArrowDownButtonClickListener = View.OnClickListener {
    }

    rootView.findViewById<View>(R.id.save_button).setOnClickListener { onSaveButtonClickListener?.onClick(it) }
    rootView.findViewById<View>(R.id.share_button).setOnClickListener { onShareButtonClickListener?.onClick(it) }
    rootView.findViewById<View>(R.id.like_button).setOnClickListener { onLikeButtonClickListener?.onClick(it) }
    rootView.findViewById<View>(R.id.dislike_button).setOnClickListener { onDislikeButtonClickListener?.onClick(it) }
    initClickListeners()
    bottomActionsRow.visibility = View.GONE

    (fullscreenButton.parent as? android.view.ViewGroup)?.removeView(fullscreenButton)
    (liveVideoIndicator.parent as? android.view.ViewGroup)?.removeView(liveVideoIndicator)
    youtubePlayerSeekBar.addViewToHeader(liveVideoIndicator)
    youtubePlayerSeekBar.addViewToHeader(fullscreenButton)
    updateCompact()
  }

  private fun initClickListeners() {
    youTubePlayer.addListener(youtubePlayerSeekBar)
    youTubePlayer.addListener(fadeControlsContainer)
    youTubePlayer.addListener(youTubePlayerStateListener)

    youtubePlayerSeekBar.youtubePlayerSeekBarListener = object : YouTubePlayerSeekBarListener {
      override fun seekTo(time: Float) {
        pendingSeekSecond = null
        youTubePlayer.seekTo(time)
      }
    }

    val gestureDetector = android.view.GestureDetector(panel.context, object : android.view.GestureDetector.SimpleOnGestureListener() {
      private var startX = 0f
      private var isDragging = false

      override fun onDown(e: MotionEvent): Boolean {
        startX = e.x
        isDragging = false
        return true
      }

      override fun onDoubleTap(e: MotionEvent): Boolean {
        if (isLiveVideo) return true
        if (isLocked) return false
        val viewWidth = panel.width
        val touchX = e.x

        if (touchX < viewWidth * 0.35) {
          seekByDoubleTap(-1)
        } else if (touchX > viewWidth * 0.65) {
          seekByDoubleTap(1)
        }
        return true
      }

      override fun onLongPress(e: MotionEvent) {
        if (!isDragging) startHoldSpeed()
      }

      override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (isCompact && !fadeControlsContainer.isDisabled) {
          isRevealedByUser = true
          updateCompact()
          fadeControlsContainer.setVisible(true)
          return true
        }
        fadeControlsContainer.toggleVisibility()
        return true
      }

      override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        if (isLocked) return false
        if (!isFullscreenMode) return false
        if (Math.abs(distanceY) < Math.abs(distanceX)) return false

        isDragging = true
        val sensitivity = 0.005f
        val isLeftHalf = startX < (panel.width / 2)

        if (isLeftHalf) {
          // Brightness
          brightnessLevel = (brightnessLevel + (distanceY * sensitivity)).coerceIn(0.01f, 1f)
          val activity = findActivity(panel.context)
          activity?.window?.attributes = activity?.window?.attributes?.apply {
            screenBrightness = brightnessLevel
          }
          showVbOverlay(isBrightness = true, level = brightnessLevel)
        } else {
          // Volume
          volumeLevel = (volumeLevel + (distanceY * sensitivity)).coerceIn(0f, 1f)
          val newVolume = (volumeLevel * maxVolume).toInt()
          audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVolume, 0)
          showVbOverlay(isBrightness = false, level = volumeLevel)
        }
        return true
      }
    })

    // The visible controls cover the panel, and a seek makes them appear while the video buffers,
    // so both take the same gestures: otherwise only the first double tap would seek.
    val gestureListener = View.OnTouchListener { _, event ->
      gestureDetector.onTouchEvent(event)
      if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
        endHoldSpeed()
      }
      true
    }
    panel.setOnTouchListener(gestureListener)
    controlsContainer.setOnTouchListener(gestureListener)
    playPauseButton.setOnClickListener { onPlayButtonPressed() }
    fullscreenButton.setOnClickListener { onFullscreenButtonListener.onClick(fullscreenButton) }
    arrowDownButton.setOnClickListener { onArrowDownButtonClickListener.onClick(arrowDownButton) }
    moreVideoContainer.setOnClickListener { onMoreVideoButtonClickListener?.onClick(moreVideoButton) }
    ccButton.setOnClickListener { onCcButtonClickListener?.onClick(ccButton) }
    settingsButton.setOnClickListener { onSettingsButtonClickListener?.onClick(settingsButton) }
    qualityButton.setOnClickListener { onQualityButtonClickListener?.onClick(qualityButton) }
    speedButton.setOnClickListener { onSpeedButtonClickListener?.onClick(speedButton) }
    volumeBoostButton.setOnClickListener { onVolumeBoostButtonClickListener?.onClick(volumeBoostButton) }
    ContextCompat.getDrawable(volumeBoostButton.context, R.drawable.ayp_ic_volume_up)?.mutate()?.let { icon ->
      val size = (16 * volumeBoostButton.resources.displayMetrics.density).toInt()
      icon.setBounds(0, 0, size, size)
      icon.setTint(Color.WHITE)
      volumeBoostButton.setCompoundDrawables(icon, null, null, null)
    }
  }

  private fun seekByDoubleTap(direction: Int) {
    val now = SystemClock.uptimeMillis()
    val sinceLast = now - lastDoubleTapSeekAt
    // Right after a seek the player still reports the old time, so add to where it is heading.
    val from = pendingSeekSecond?.takeIf { sinceLast < PENDING_SEEK_TIMEOUT_MS } ?: currentSecond
    var target = (from + direction * SEEK_STEP_SECONDS).coerceAtLeast(0f)
    if (videoDuration > 0f) target = target.coerceAtMost(videoDuration)
    seekedSeconds = if (direction == seekDirection && sinceLast < SEEK_REPEAT_WINDOW_MS) {
      seekedSeconds + SEEK_STEP_SECONDS
    } else {
      SEEK_STEP_SECONDS
    }
    seekDirection = direction
    lastDoubleTapSeekAt = now
    pendingSeekSecond = target
    youTubePlayer.seekTo(target)

    if (direction < 0) {
      rewindFeedbackText.text = "-${seekedSeconds}s"
      animateFeedback(rewindFeedback, hideRewindFeedback, forwardFeedback, hideForwardFeedback)
    } else {
      forwardFeedbackText.text = "+${seekedSeconds}s"
      animateFeedback(forwardFeedback, hideForwardFeedback, rewindFeedback, hideRewindFeedback)
    }
  }

  private fun startHoldSpeed() {
    if (isHoldingSpeed || isLocked || isLiveVideo || !isVideoPlaying) return
    if (holdSpeedListener?.invoke(true) != true) return
    isHoldingSpeed = true
    holdSpeedIndicator.visibility = View.VISIBLE
    panel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
  }

  private fun endHoldSpeed() {
    if (!isHoldingSpeed) return
    isHoldingSpeed = false
    holdSpeedIndicator.visibility = View.GONE
    holdSpeedListener?.invoke(false)
  }

  /**
   * Press and hold on the video: called with true when it starts and false when the finger lifts.
   * Return false from the start call if holding should do nothing (e.g. already playing at 2x).
   */
  fun setHoldSpeedListener(listener: (holding: Boolean) -> Boolean) {
    holdSpeedListener = listener
  }

  /** The volume boost button is only shown once a listener is set. */
  fun setVolumeBoostButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onVolumeBoostButtonClickListener = listener
    volumeBoostButton.visibility = qualityButton.visibility
    return this
  }

  fun setVolumeBoostLabel(label: String, isBoosted: Boolean = false) {
    volumeBoostButton.text = label
    volumeBoostButton.setTextColor(if (isBoosted) 0xFFFF5252.toInt() else Color.WHITE)
  }

  private fun animateFeedback(view: View, hide: Runnable, other: View, hideOther: Runnable) {
    other.removeCallbacks(hideOther)
    other.animate().cancel()
    other.visibility = View.GONE

    view.removeCallbacks(hide)
    view.animate().cancel()
    if (view.visibility != View.VISIBLE) view.alpha = 0f
    view.visibility = View.VISIBLE
    view.animate().alpha(1f).setDuration(200).withEndAction(null).start()
    view.postDelayed(hide, FEEDBACK_DURATION_MS)
  }

  private fun fadeOutFeedback(view: View) {
    view.animate().alpha(0f).setDuration(200).withEndAction { view.visibility = View.GONE }.start()
  }

  override fun showVideoTitle(show: Boolean): PlayerUiController {
    videoTitle.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun setVideoTitle(videoTitle: String): PlayerUiController {
    this.videoTitle.text = videoTitle
    return this
  }

  override fun showUi(show: Boolean): PlayerUiController {
    fadeControlsContainer.isDisabled = !show
    fadeControlsContainer.setVisible(show)
    return this
  }

  override fun showPlayPauseButton(show: Boolean): PlayerUiController {
    playPauseButton.visibility = if (show) View.VISIBLE else View.GONE

    isPlayPauseButtonEnabled = show
    return this
  }

  override fun enableLiveVideoUi(enable: Boolean): PlayerUiController {
    isLiveVideo = enable
    youtubePlayerSeekBar.setLiveMode(enable)
    liveVideoIndicator.visibility = if (enable) View.VISIBLE else View.GONE
    return this
  }

  override fun setCustomAction1(
    icon: Drawable,
    clickListener: View.OnClickListener?
  ): PlayerUiController {
    customActionLeft.setImageDrawable(icon)
    customActionLeft.setOnClickListener(clickListener)
    showCustomAction1(true)
    return this
  }

  override fun setCustomAction2(
    icon: Drawable,
    clickListener: View.OnClickListener?
  ): PlayerUiController {
    customActionRight.setImageDrawable(icon)
    customActionRight.setOnClickListener(clickListener)
    showCustomAction2(true)
    return this
  }

  override fun showCustomAction1(show: Boolean): PlayerUiController {
    isCustomActionLeftEnabled = show
    customActionLeft.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun showCustomAction2(show: Boolean): PlayerUiController {
    isCustomActionRightEnabled = show
    customActionRight.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  private var isMenuButtonEnabled = false
  private var isQuickControlsEnabled = true

  override fun showMenuButton(show: Boolean): PlayerUiController {
    isMenuButtonEnabled = show
    extraViewsContainer.visibility = if (show || isQuickControlsEnabled) View.VISIBLE else View.GONE
    settingsButton.visibility = if (show || isQuickControlsEnabled) View.VISIBLE else View.GONE
    ccButton.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  fun showQuickControls(show: Boolean): PlayerUiController {
    isQuickControlsEnabled = show
    qualityButton.visibility = if (show) View.VISIBLE else View.GONE
    speedButton.visibility = if (show) View.VISIBLE else View.GONE
    volumeBoostButton.visibility =
      if (show && onVolumeBoostButtonClickListener != null) View.VISIBLE else View.GONE
    extraViewsContainer.visibility = if (show || isMenuButtonEnabled) View.VISIBLE else View.GONE
    settingsButton.visibility = if (show || isMenuButtonEnabled) View.VISIBLE else View.GONE
    return this
  }

  fun setQualityButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onQualityButtonClickListener = listener
    return this
  }

  fun setSpeedButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onSpeedButtonClickListener = listener
    return this
  }

  fun setQualityLabel(label: String) {
    qualityButton.text = label
  }

  fun setSpeedLabel(label: String, isBoosted: Boolean = false) {
    speedButton.text = label
    speedButton.setTextColor(if (isBoosted) 0xFFFF5252.toInt() else Color.WHITE)
  }

  override fun setMenuButtonClickListener(customMenuButtonClickListener: View.OnClickListener): PlayerUiController {
    onMenuButtonClickListener = customMenuButtonClickListener
    onSettingsButtonClickListener = customMenuButtonClickListener
    return this
  }

  override fun showArrowDownButton(show: Boolean): PlayerUiController {
    arrowDownButton.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun setArrowDownButtonClickListener(customArrowDownButtonClickListener: View.OnClickListener): PlayerUiController {
    onArrowDownButtonClickListener = customArrowDownButtonClickListener
    return this
  }

  fun setLikeButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onLikeButtonClickListener = listener
    return this
  }

  fun setDislikeButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onDislikeButtonClickListener = listener
    return this
  }

  fun setSaveButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onSaveButtonClickListener = listener
    return this
  }

  fun setShareButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onShareButtonClickListener = listener
    return this
  }

  fun setLikeCount(label: String?) {
    rootView.findViewById<TextView>(R.id.like_count).apply {
      text = label.orEmpty()
      visibility = if (label.isNullOrBlank()) View.GONE else View.VISIBLE
    }
  }

  fun setVideoAuthor(author: String) {
    rootView.findViewById<TextView>(R.id.video_author).apply {
      text = author
      visibility = if (isFullscreenMode && author.isNotBlank()) View.VISIBLE else View.GONE
    }
  }

  fun setPlaylistButtonClickListener(listener: View.OnClickListener) {
    playlistButton.setOnClickListener(listener)
  }

  fun showPlaylistButton(show: Boolean) {
    playlistButton.visibility = if (show) View.VISIBLE else View.GONE
    moreVideoContainer.visibility = View.VISIBLE
  }

  fun setMoreVideoButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onMoreVideoButtonClickListener = listener
    return this
  }

  private var isLockButtonEnabled = false

  override fun showLockButton(show: Boolean): PlayerUiController {
    isLockButtonEnabled = show
    lockButton.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun setLockButton(
    icon: Drawable,
    clickListener: View.OnClickListener?
  ): PlayerUiController {
    lockButton.setImageDrawable(icon)
    lockButton.setOnClickListener(clickListener)
    lockButton.visibility = if (isLockButtonEnabled) View.VISIBLE else View.GONE
    return this
  }

  fun hideAllControlsExceptLock() {
    rootView.findViewById<View>(R.id.video_author).visibility = View.GONE
    videoTitle.visibility = View.GONE
    playPauseButton.visibility = View.GONE
    youTubeButton.visibility = View.GONE
    fullscreenButton.visibility = View.GONE
    customActionLeft.visibility = View.GONE
    customActionRight.visibility = View.GONE
    arrowDownButton.visibility = View.GONE
    youtubePlayerSeekBar.visibility = View.GONE
    liveVideoIndicator.visibility = View.GONE
    extraViewsContainer.visibility = View.GONE
    lockButton.visibility = View.VISIBLE
    bottomActionsRow.visibility = View.GONE
  }

  fun setShowBottomActions(show: Boolean) {
    showBottomActions = show
    if (controlsContainer.visibility == View.VISIBLE) {
        bottomActionsRow.visibility = if (show) View.VISIBLE else View.GONE
    }
  }

  fun showAllControls() {
    if (isPlayPauseButtonEnabled) playPauseButton.visibility = View.VISIBLE
    if (isCustomActionLeftEnabled) customActionLeft.visibility = View.VISIBLE
    if (isCustomActionRightEnabled) customActionRight.visibility = View.VISIBLE
    rootView.findViewById<View>(R.id.video_author).visibility = if (isFullscreenMode) View.VISIBLE else View.GONE
    videoTitle.visibility = View.VISIBLE
    fullscreenButton.visibility = View.VISIBLE
    arrowDownButton.visibility = View.VISIBLE
    youtubePlayerSeekBar.visibility = View.VISIBLE
    enableLiveVideoUi(isLiveVideo)
    bottomActionsRow.visibility = if (showBottomActions) View.VISIBLE else View.GONE
    extraViewsContainer.visibility = if (isMenuButtonEnabled || isQuickControlsEnabled) View.VISIBLE else View.GONE
    lockButton.visibility = if (isLockButtonEnabled) View.VISIBLE else View.GONE
  }

  override fun showCurrentTime(show: Boolean): PlayerUiController {
    youtubePlayerSeekBar.videoCurrentTimeTextView.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun showDuration(show: Boolean): PlayerUiController {
    youtubePlayerSeekBar.videoDurationTextView.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun showSeekBar(show: Boolean): PlayerUiController {
    youtubePlayerSeekBar.seekBar.visibility = if (show) View.VISIBLE else View.INVISIBLE
    return this
  }

  override fun showBufferingProgress(show: Boolean): PlayerUiController {
    youtubePlayerSeekBar.showBufferingProgress = show
    return this
  }

  override fun showYouTubeButton(show: Boolean): PlayerUiController {
    youTubeButton.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun addView(view: View): PlayerUiController {
    extraViewsContainer.addView(view, 0)
    return this
  }

  override fun removeView(view: View): PlayerUiController {
    extraViewsContainer.removeView(view)
    return this
  }

  override fun getMenu(): YouTubePlayerMenu = youTubePlayerMenu

  override fun showFullscreenButton(show: Boolean): PlayerUiController {
    fullscreenButton.visibility = if (show) View.VISIBLE else View.GONE
    return this
  }

  override fun setFullscreenButtonClickListener(customFullscreenButtonClickListener: View.OnClickListener): PlayerUiController {

    onFullscreenButtonListener = customFullscreenButtonClickListener
    return this
  }

  private fun onPlayButtonPressed() {
    if (isPlaying)
      youTubePlayer.pause()
    else
      youTubePlayer.play()
  }

  private fun updateState(state: PlayerConstants.PlayerState) {
    when (state) {
      PlayerConstants.PlayerState.ENDED -> isPlaying = false
      PlayerConstants.PlayerState.PAUSED -> isPlaying = false
      PlayerConstants.PlayerState.PLAYING -> isPlaying = true
      else -> {}
    }

    updatePlayPauseButtonIcon(!isPlaying)
  }

  private fun updatePlayPauseButtonIcon(playing: Boolean) {
    val drawable = if (playing) R.drawable.ayp_ic_pause_36dp else R.drawable.ayp_ic_play_36dp
    playPauseButton.setImageResource(drawable)
  }

  fun setCcButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onCcButtonClickListener = listener
    return this
  }

  fun setSettingsButtonClickListener(listener: View.OnClickListener): PlayerUiController {
    onSettingsButtonClickListener = listener
    return this
  }

  fun setCcEnabled(isEnabled: Boolean) {
    val drawable = if (isEnabled) R.drawable.ayp_ic_cc_on else R.drawable.ayp_ic_cc_off
    ccButton.setImageResource(drawable)
    ccButton.clearColorFilter()
  }

  fun getMoreVideoThumbnail(): ImageView = moreVideoButton

  // --- Volume/Brightness helpers ---

  fun setFullscreenMode(fullscreen: Boolean) {
    isFullscreenMode = fullscreen
    val iconRes = if (fullscreen) {
      R.drawable.ayp_ic_close_fullscreen_24dp
    } else {
      R.drawable.ayp_ic_fullscreen_24dp
    }
    fullscreenButton.setImageResource(iconRes)
    fullscreenButton.clearColorFilter()
  }

  /**
   * A narrow fullscreen has no room for the title next to the buttons: they move to their own row
   * under it. [topInsetPx] keeps the header clear of a camera cutout.
   */
  fun setPortraitFullscreen(portrait: Boolean, topInsetPx: Int) {
    val title = videoTitle.layoutParams as RelativeLayout.LayoutParams
    val author = rootView.findViewById<View>(R.id.video_author)
    val authorParams = author.layoutParams as RelativeLayout.LayoutParams
    val buttons = extraViewsContainer.layoutParams as RelativeLayout.LayoutParams
    if (portrait) {
      title.removeRule(RelativeLayout.START_OF)
      authorParams.removeRule(RelativeLayout.START_OF)
      buttons.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
      buttons.addRule(RelativeLayout.BELOW, R.id.video_author)
    } else {
      buttons.removeRule(RelativeLayout.BELOW)
      buttons.addRule(RelativeLayout.ALIGN_PARENT_TOP)
      title.addRule(RelativeLayout.START_OF, R.id.extra_views_container)
      authorParams.addRule(RelativeLayout.START_OF, R.id.extra_views_container)
    }
    videoTitle.layoutParams = title
    author.layoutParams = authorParams
    extraViewsContainer.layoutParams = buttons
    controlsContainer.setPadding(0, if (portrait) topInsetPx else 0, 0, 0)
    // The bottom row has no room for the label.
    rootView.findViewById<View>(R.id.more_video_label).visibility = if (portrait) View.GONE else View.VISIBLE
    // Previous, play, next and lock share one row: pull them together so it fits a narrow screen.
    val density = lockButton.resources.displayMetrics.density
    listOf(customActionLeft, customActionRight).forEach { button ->
      val params = button.layoutParams as RelativeLayout.LayoutParams
      val margin = ((if (portrait) 20 else 32) * density).toInt()
      params.setMargins(margin, margin, margin, margin)
      button.layoutParams = params
    }
    val lock = lockButton.layoutParams as RelativeLayout.LayoutParams
    lock.marginEnd = ((if (portrait) 16 else 24) * density).toInt()
    lockButton.layoutParams = lock
  }

  private fun showVbOverlay(isBrightness: Boolean, level: Float) {
    val percent = (level * 100).toInt()

    // Set icon
    val iconRes = if (isBrightness) {
      if (level > 0.5f) R.drawable.ayp_ic_brightness_high else R.drawable.ayp_ic_brightness_low
    } else {
      when {
        level <= 0f -> R.drawable.ayp_ic_volume_off
        level < 0.5f -> R.drawable.ayp_ic_volume_down
        else -> R.drawable.ayp_ic_volume_up
      }
    }
    vbOverlayIcon.setImageResource(iconRes)
    vbOverlayProgress.progress = percent
    vbOverlayText.text = "$percent%"

    vbOverlay.visibility = View.VISIBLE

    // Auto-hide after 1 second
    hideOverlayHandler.removeCallbacks(hideOverlayRunnable)
    hideOverlayHandler.postDelayed(hideOverlayRunnable, 1000)
  }

  private fun findActivity(context: android.content.Context): android.app.Activity? {
    var ctx = context
    while (ctx is android.content.ContextWrapper) {
      if (ctx is android.app.Activity) return ctx
      ctx = ctx.baseContext
    }
    return null
  }
}
