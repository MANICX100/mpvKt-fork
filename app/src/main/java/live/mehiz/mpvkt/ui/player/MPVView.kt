package live.mehiz.mpvkt.ui.player

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.system.Os
import android.util.AttributeSet
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.KeyMapping
import `is`.xyz.mpv.MPV
import live.mehiz.mpvkt.preferences.AdvancedPreferences
import live.mehiz.mpvkt.preferences.AudioPreferences
import live.mehiz.mpvkt.preferences.DecoderPreferences
import live.mehiz.mpvkt.preferences.PlayerPreferences
import live.mehiz.mpvkt.preferences.SubtitlesPreferences
import live.mehiz.mpvkt.ui.player.controls.components.panels.toColorHexString
import live.mehiz.mpvkt.util.ConfigDirs
import live.mehiz.mpvkt.util.NativeHardwareProfile
import live.mehiz.mpvkt.util.NativePerfBridge
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.reflect.KProperty

@Suppress("TooManyFunctions")
class MPVView(context: Context, attributes: AttributeSet? = null) : BaseMPVView(context, attributes), KoinComponent {

  private val audioPreferences: AudioPreferences by inject()
  private val playerPreferences: PlayerPreferences by inject()
  private val decoderPreferences: DecoderPreferences by inject()
  private val advancedPreferences: AdvancedPreferences by inject()
  private val subtitlesPreferences: SubtitlesPreferences by inject()

  @Volatile
  var isExiting = false

  private var lastSurfaceFrameRate = 0f
  private var requestedFrameRate = 0f
  private var directAspect = 0.0

  // The embedded VO only accepts MediaCodec buffers. It cannot composite
  // subtitles, effects or the mpv OSD. Keep the GPU for those sessions.
  fun probeDirectOutput(uri: Uri): Double {
    val prefs = decoderPreferences
    val compatible = prefs.tryHWDecoding.get() && !prefs.useYUV420P.get() &&
      prefs.debanding.get() == Debanding.None && prefs.sharpenFilter.get() == 0f &&
      VideoFilters.entries.none { it.preference(prefs).get() != 0 } &&
      advancedPreferences.enabledStatisticsPage.get() == 0 &&
      advancedPreferences.mpvConfStorageUri.get().isBlank() &&
      advancedPreferences.mpvConf.get() == advancedPreferences.mpvConf.defaultValue() &&
      playerPreferences.videoAspect.get() == VideoAspect.Fit
    if (!compatible || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0.0
    return runCatching { directVideoAspect(uri) }.getOrDefault(0.0)
  }

  fun enableDirectOutput(aspect: Double) {
    if (aspect <= 0.0 || !aspect.isFinite()) return
    directAspect = aspect
    // MediaCodec already queues frames on the direct surface.
    // Keep the threaded demuxer for concurrent audio and video reads.
    mpv.setPropertyString("vd-queue-enable", "no")
    setVo("mediacodec_embed")
    requestLayout()
  }

  @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
  private fun directVideoAspect(uri: Uri): Double {
    val extractor = MediaExtractor()
    try {
      extractor.setDataSource(context, uri, null)
      val tracks = List(extractor.trackCount) { extractor.getTrackFormat(it) }
      val video = tracks.singleOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == false }
        ?: return 0.0
      val mime = video.getString(MediaFormat.KEY_MIME)
      val compatible = (mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC) &&
        video.getInteger(MediaFormat.KEY_ROTATION, 0) == 0
      val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
      val decoder = codecs.findDecoderForFormat(video)
      val hardware = codecs.codecInfos.any { it.name == decoder && it.isHardwareAccelerated }
      return if (compatible && hardware) {
        video.getInteger(MediaFormat.KEY_WIDTH).toDouble() / video.getInteger(MediaFormat.KEY_HEIGHT)
      } else {
        0.0
      }
    } finally {
      extractor.release()
    }
  }

  // The platform can advertise a decoder which fails to open at runtime.
  fun verifyDirectOutput() {
    if (directAspect > 0.0 && mpv.getPropertyString("hwdec-current") != "mediacodec") {
      useGpu()
      mpv.setPropertyString("vid", "auto")
    }
  }

  fun useGpu() {
    if (directAspect == 0.0) return
    directAspect = 0.0
    mpv.setPropertyString("vd-queue-enable", "yes")
    setVo("gpu")
    requestLayout()
  }

  fun updateDirectAspect(aspect: Double) {
    if (!aspect.isFinite()) return
    if (directAspect > 0.0 && aspect > 0.0 && aspect != directAspect) {
      directAspect = aspect
      requestLayout()
    }
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    if (directAspect > 0.0) {
      val w = measuredWidth
      val h = measuredHeight
      setMeasuredDimension(minOf(w, (h * directAspect).roundToInt()), minOf(h, (w / directAspect).roundToInt()))
    }
  }

  fun initializePlayer(configDir: String, cacheDir: String) {
    // Point Fontconfig to app-internal fonts.conf + cacheDir before mpv initializes
    // so libass never stalls scanning /system/fonts on frame 1.
    val fontsConf = File(context.filesDir, "fonts.conf")
    if (fontsConf.exists()) {
      runCatching { Os.setenv("FONTCONFIG_FILE", fontsConf.absolutePath, true) }
    }
    MpvEngine.attach(mpv)
    initialize(configDir, cacheDir)
  }

  fun destroyPlayer() {
    MpvEngine.detach(mpv)
    destroy()
  }

  // Match the window mode. A 66 fps vote can be rounded down to 60 Hz.
  fun updateSurfaceFrameRate(effectiveFps: Float) {
    requestedFrameRate = effectiveFps
    val surface = holder.surface
    val canUpdate = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
      effectiveFps > 0f &&
      abs(effectiveFps - lastSurfaceFrameRate) >= 0.25f &&
      surface != null &&
      surface.isValid
    if (!canUpdate) return
    runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        surface.setFrameRate(
          effectiveFps,
          Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
          Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
        )
      } else {
        surface.setFrameRate(effectiveFps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
      }
      lastSurfaceFrameRate = effectiveFps
    }
  }

  override fun surfaceCreated(holder: SurfaceHolder) {
    super.surfaceCreated(holder)
    lastSurfaceFrameRate = 0f
    updateSurfaceFrameRate(requestedFrameRate)
    // mpv-android-lib 0.2.2 initializes with pause=true; ensure playback starts immediately.
    if (!isExiting) {
      mpv.setPropertyBoolean("pause", false)
    }
  }

  /**
   * Returns the video aspect ratio. Rotation is taken into account.
   */
  fun getVideoOutAspect(): Double? {
    return MpvEngine.getPropertyDouble("video-params/aspect")?.let {
      if (it < 0.001) return 0.0
      if ((MpvEngine.getPropertyInt("video-params/rotate") ?: 0) % 180 == 90) 1.0 / it else it
    }
  }

  class TrackDelegate(private val name: String) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): Int {
      val v = MpvEngine.getPropertyString(name)
      // we can get null here for "no" or other invalid value
      return v?.toIntOrNull() ?: -1
    }
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
      if (value == -1) MpvEngine.setPropertyString(name, "no") else MpvEngine.setPropertyInt(name, value)
    }
  }

  var sid: Int by TrackDelegate("sid")
  var secondarySid: Int by TrackDelegate("secondary-sid")
  var aid: Int by TrackDelegate("aid")

  override fun initOptions() {
    val hw = NativePerfBridge.hardwareProfile
    configureDecoderAndQueue(hw)
    configureGpuPipeline()
    configureSyncAndDemuxer(hw)

    mpv.setOptionString("msg-level", "all=" + if (advancedPreferences.verboseLogging.get()) "v" else "warn")
    mpv.setPropertyBoolean("keep-open", true)
    mpv.setPropertyBoolean("input-default-bindings", true)

    // Disable unused built-in mpv Lua scripts to cut startup latency and Lua VM RAM
    // (keep stats script enabled for optional on-screen stats overlay).
    mpv.setOptionString("osc", "no")
    mpv.setOptionString("osd-bar", "no")
    mpv.setOptionString("load-osd-console", "no")
    mpv.setOptionString("load-auto-profiles", "no")
    mpv.setOptionString("load-select", "no")
    mpv.setOptionString("ytdl", "no")

    mpv.setOptionString("tls-verify", "yes")
    mpv.setOptionString("tls-ca-file", "${ConfigDirs.configPath(context)}/cacert.pem")

    val screenshotDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
    if (!screenshotDir.exists()) screenshotDir.mkdirs()
    mpv.setOptionString("screenshot-directory", screenshotDir.path)

    VideoFilters.entries.forEach {
      val value = it.preference(decoderPreferences).get()
      if (value != 0) {
        mpv.setOptionString(it.mpvProperty, value.toString())
      }
    }
    val sharpenVal = decoderPreferences.sharpenFilter.get()
    if (sharpenVal > 0f) {
      mpv.setOptionString("sharpen", sharpenVal.toString())
    }

    mpv.setOptionString("speed", playerPreferences.defaultSpeed.get().toString())
    setupSubtitlesOptions()
    setupAudioOptions()
  }

  private fun configureDecoderAndQueue(hw: NativeHardwareProfile) {
    val hardwareCodecs = if (decoderPreferences.tryHWDecoding.get()) hardwareCodecs() else emptySet()
    val tryHw = hardwareCodecs.isNotEmpty()
    val useYuv420p = decoderPreferences.useYUV420P.get()
    val hwdecValue = when {
      !tryHw -> "no"
      useYuv420p -> "mediacodec-copy"
      else -> "mediacodec,mediacodec-copy"
    }
    mpv.setOptionString("hwdec", hwdecValue)
    // Fastest decoder per codec: dedicated hardware, otherwise dav1d for AV1 and FFmpeg for the rest.
    // Android's own software codecs also answer to MediaCodec. Its AV1 one was far slower than dav1d.
    if (tryHw) mpv.setOptionString("hwdec-codecs", hardwareCodecs.joinToString(","))

    // Native NDK AMediaCodec (bypasses Java JNI MediaCodec overhead) + max VPU operating rate
    // so hardware decoders run at peak clock for 4K60 100Mbps+ and 1.1x-4x speeds.
    mpv.setOptionString("vd-lavc-o", "ndk_codec=1,operating_rate=240")

    // Decoupled asynchronous video decode queue:
    // Cap at 3 samples for HW MediaCodec so AImageReader/MediaCodec's surface buffer pool
    // can never be exhausted; use 16 samples for software fallback.
    mpv.setOptionString("vd-queue-enable", "yes")
    mpv.setOptionString("vd-queue-max-samples", if (tryHw) "3" else "16")
    mpv.setOptionString("vd-queue-max-secs", "2")
    mpv.setOptionString("vd-queue-max-bytes", hw.vdQueueMaxBytes.toString())

    // Fast multi-threaded software fallback tuned to Zig-probed SoC topology + direct rendering
    mpv.setOptionString("vd-lavc-fast", "yes")
    mpv.setOptionString("vd-lavc-dr", "yes")
    mpv.setOptionString("vd-lavc-threads", hw.optimalLavcThreads.toString())

    if (useYuv420p) {
      mpv.setOptionString("vf", "format=yuv420p")
    }
  }

  private fun hardwareCodecs(): Set<String> = runCatching {
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
      .filter { !it.isEncoder && it.isHardware() }
      .flatMap { it.supportedTypes.asList() }
      .mapNotNullTo(mutableSetOf()) { MPV_CODECS[it.lowercase()] }
  }.getOrDefault(MPV_CODECS.values.toSet())

  private fun MediaCodecInfo.isHardware(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    isHardwareAccelerated
  } else {
    val codec = name.lowercase()
    !codec.startsWith("omx.google.") && !codec.startsWith("c2.android.") && ".sw." !in codec
  }

  private fun configureGpuPipeline() {
    // Use `vo=gpu` + `gpu-api=opengl` for true zero-copy MediaCodec (`hwdec_aimagereader` / SurfaceTexture).
    // On Android, `gpu-next` + Vulkan currently falls back to CPU `mediacodec-copy` (~25MB/frame readback)
    // and `gpu-next` + OpenGL suffers from long-session GL memory leaks (mpv-player/mpv#12708).
    setVo("gpu")
    mpv.setOptionString("gpu-api", "opengl")
    mpv.setOptionString("profile", "fast")

    val canUseDumbMode = decoderPreferences.sharpenFilter.get() <= 0f &&
      decoderPreferences.debanding.get() != Debanding.GPU
    mpv.setOptionString("gpu-shader-cache", "yes")
    mpv.setOptionString("gpu-shader-cache-dir", ConfigDirs.shaderCachePath(context))
    mpv.setOptionString("fbo-format", "rgba8")
    mpv.setOptionString("swapchain-depth", "2")
    // Let mpv pace frames against audio. Waiting for every display refresh
    // here can block decoding when playback outruns the panel.
    mpv.setOptionString("opengl-swapinterval", "0")
    mpv.setOptionString("gpu-dumb-mode", if (canUseDumbMode) "yes" else "no")
    mpv.setOptionString("scale", "bilinear")
    mpv.setOptionString("dscale", "bilinear")
    mpv.setOptionString("cscale", "bilinear")
    mpv.setOptionString("dither", "no")
    mpv.setOptionString("correct-downscaling", "no")
    mpv.setOptionString("linear-downscaling", "no")
    mpv.setOptionString("sigmoid-upscaling", "no")
    mpv.setOptionString("interpolation", "no")
    mpv.setOptionString("blend-subtitles", "no")
  }

  private fun configureSyncAndDemuxer(hw: NativeHardwareProfile) {
    // Prefer `opensles` first: its monotonic buffer clock eliminates the 80-107ms video cadence
    // stutter spikes caused by quantized Android AudioTrack/AAudio HAL timestamp jumps.
    mpv.setOptionString("ao", "opensles,aaudio,audiotrack")
    mpv.setOptionString("video-sync", "audio")
    // Follow the reported audio clock directly, including after startup and seeks.
    mpv.setOptionString("autosync", "0")
    // Keep samples queued at the old speed short. OpenSL ES sizes its
    // callback independently of the mpv audio buffer.
    mpv.setOptionString("opensles-buffer-size-in-ms", "100")
    mpv.setOptionString("opensles-frames-per-enqueue", "2400")
    mpv.setOptionString("audio-buffer", "0.05")
    mpv.setOptionString("initial-audio-sync", "yes")
    // Wait for the first rendered frame before starting the audio clock.
    mpv.setOptionString("video-latency-hacks", "no")
    mpv.setOptionString("framedrop", "vo")
    mpv.setOptionString("hr-seek-framedrop", "yes")

    // Threaded demuxer with RAM-scaled readahead prevents I/O starvation on 100Mbps+ 4K streams
    mpv.setOptionString("demuxer-thread", "yes")
    // Bound local read bursts. Cached network streams retain the larger cache-secs target.
    mpv.setOptionString("demuxer-readahead-secs", "3")
    mpv.setOptionString("demuxer-max-bytes", hw.demuxerMaxBytes.toString())
    mpv.setOptionString("demuxer-max-back-bytes", hw.demuxerMaxBackBytes.toString())
  }

  override fun observeProperties() {
    for ((name, format) in observedProps) mpv.observeProperty(name, format)
  }

  override fun postInitOptions() {
    when (decoderPreferences.debanding.get()) {
      Debanding.None -> {}
      Debanding.CPU -> mpv.command("vf", "add", "@deband:gradfun=radius=12")
      Debanding.GPU -> mpv.setOptionString("deband", "yes")
    }

    advancedPreferences.enabledStatisticsPage.get().let {
      if (it != 0) {
        mpv.command("script-binding", "stats/display-stats-toggle")
        mpv.command("script-binding", "stats/display-page-$it")
      }
    }
  }

  @Suppress("ReturnCount")
  fun onKey(event: KeyEvent): Boolean {
    if (event.action == KeyEvent.ACTION_MULTIPLE || KeyEvent.isModifierKey(event.keyCode)) {
      return false
    }

    var mapped = KeyMapping[event.keyCode]
    if (mapped == null) {
      // Fallback to produced glyph
      if (!event.isPrintingKey) {
        if (event.repeatCount == 0) {
          Log.d(TAG, "Unmapped non-printable key ${event.keyCode}")
        }
        return false
      }

      val ch = event.unicodeChar
      if (ch.and(KeyCharacterMap.COMBINING_ACCENT) != 0) {
        return false // dead key
      }
      mapped = ch.toChar().toString()
    }

    if (event.repeatCount > 0) {
      return true // eat event but ignore it, mpv has its own key repeat
    }

    val mod: MutableList<String> = mutableListOf()
    event.isShiftPressed && mod.add("shift")
    event.isCtrlPressed && mod.add("ctrl")
    event.isAltPressed && mod.add("alt")
    event.isMetaPressed && mod.add("meta")

    val action = if (event.action == KeyEvent.ACTION_DOWN) "keydown" else "keyup"
    mod.add(mapped)
    mpv.command(action, mod.joinToString("+"))

    return true
  }

  private val observedProps = mapOf(
    "sid" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "secondary-sid" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
    "video-params/aspect" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
    "container-fps" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
    "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
    "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,

    "user-data/mpvkt/show_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/toggle_ui" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/show_panel" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/set_button_title" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/reset_button_title" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/toggle_button" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/seek_by" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/seek_to" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/seek_by_with_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/seek_to_with_text" to MPV.mpvFormat.MPV_FORMAT_STRING,
    "user-data/mpvkt/software_keyboard" to MPV.mpvFormat.MPV_FORMAT_STRING,
  )

  private fun setupAudioOptions() {
    mpv.setOptionString("alang", audioPreferences.preferredLanguages.get())
    mpv.setOptionString("audio-delay", (audioPreferences.defaultAudioDelay.get() / 1000.0).toString())
    mpv.setOptionString("audio-pitch-correction", if (audioPreferences.audioPitchCorrection.get()) "yes" else "no")
    mpv.setOptionString("volume-max", (audioPreferences.volumeBoostCap.get() + 100).toString())
  }

  // Setup
  private fun setupSubtitlesOptions() {
    mpv.setOptionString("slang", subtitlesPreferences.preferredLanguages.get())

    mpv.setOptionString("sub-fonts-dir", ConfigDirs.cachePath(context) + "/")
    mpv.setOptionString("sub-delay", (subtitlesPreferences.defaultSubDelay.get() / 1000.0).toString())
    mpv.setOptionString("sub-speed", subtitlesPreferences.defaultSubSpeed.get().toString())
    mpv.setOptionString(
      "secondary-sub-delay",
      (subtitlesPreferences.defaultSecondarySubDelay.get() / 1000.0).toString(),
    )

    mpv.setOptionString("sub-font", subtitlesPreferences.font.get())
    if (subtitlesPreferences.overrideAssSubs.get()) {
      mpv.setOptionString("sub-ass-override", "force")
      mpv.setOptionString("sub-ass-justify", "yes")
    }
    mpv.setOptionString("sub-font-size", subtitlesPreferences.fontSize.get().toString())
    mpv.setOptionString("sub-bold", if (subtitlesPreferences.bold.get()) "yes" else "no")
    mpv.setOptionString("sub-italic", if (subtitlesPreferences.italic.get()) "yes" else "no")
    mpv.setOptionString("sub-justify", subtitlesPreferences.justification.get().value)
    mpv.setOptionString("sub-color", subtitlesPreferences.textColor.get().toColorHexString())
    mpv.setOptionString("sub-back-color", subtitlesPreferences.backgroundColor.get().toColorHexString())
    mpv.setOptionString("sub-border-color", subtitlesPreferences.borderColor.get().toColorHexString())
    mpv.setOptionString("sub-border-size", subtitlesPreferences.borderSize.get().toString())
    mpv.setOptionString("sub-border-style", subtitlesPreferences.borderStyle.get().value)
    mpv.setOptionString("sub-shadow-offset", subtitlesPreferences.shadowOffset.get().toString())
    mpv.setOptionString("sub-pos", subtitlesPreferences.subPos.get().toString())
    mpv.setOptionString("sub-scale", subtitlesPreferences.subScale.get().toString())
  }

  private companion object {
    // Every video decoder FFmpeg can open through MediaCodec, by mpv codec name.
    val MPV_CODECS = mapOf(
      MediaFormat.MIMETYPE_VIDEO_AVC to "h264",
      MediaFormat.MIMETYPE_VIDEO_HEVC to "hevc",
      MediaFormat.MIMETYPE_VIDEO_AV1 to "av1",
      MediaFormat.MIMETYPE_VIDEO_VP9 to "vp9",
      MediaFormat.MIMETYPE_VIDEO_VP8 to "vp8",
      MediaFormat.MIMETYPE_VIDEO_MPEG2 to "mpeg2video",
      MediaFormat.MIMETYPE_VIDEO_MPEG4 to "mpeg4",
    )
  }
}
