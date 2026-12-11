package live.mehiz.mpvkt.util

import android.util.Log

/**
 * Hardware profile probed natively by `libmpvkt_native.so` (Zig 0.16.0, -OReleaseFast).
 */
data class NativeHardwareProfile(
  val totalRamMiB: Long,
  val totalCores: Int,
  val perfCores: Int,
  val simdFlags: Long,
) {
  /**
   * Adaptive demuxer forward cache budget sized for 4K high-bitrate (100+ Mbps) remuxes
   * without risking OOM on low-RAM devices.
   */
  val demuxerMaxBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 192L * 1024L * 1024L
      totalRamMiB >= 4096L -> 128L * 1024L * 1024L
      totalRamMiB >= 2048L -> 64L * 1024L * 1024L
      else -> 32L * 1024L * 1024L
    }

  /**
   * Adaptive demuxer backward seek cache budget.
   */
  val demuxerMaxBackBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 64L * 1024L * 1024L
      totalRamMiB >= 4096L -> 48L * 1024L * 1024L
      else -> 24L * 1024L * 1024L
    }

  /**
   * Adaptive asynchronous video decoder queue memory budget for bursty 4K IDR frames.
   */
  val vdQueueMaxBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 256L * 1024L * 1024L
      totalRamMiB >= 4096L -> 160L * 1024L * 1024L
      else -> 96L * 1024L * 1024L
    }

  /**
   * Optimal FFmpeg software fallback thread count matching core topology without oversubscription.
   */
  val optimalLavcThreads: Int
    get() = totalCores.coerceIn(2, 12)
}

/**
 * JNI bridge to `libmpvkt_native.so` (built with Zig `-OReleaseFast`), providing:
 * - Zero-allocation hardware/CPU topology & ARM64 SIMD probing via raw Linux syscalls
 * - Minimum kernel timer slack (`PR_SET_TIMERSLACK=1`), process nice elevation, and Android ADPF
 *   (`APerformanceHintSession`) lifecycle management for zero-stutter 4K frame pacing
 * - Fast Linux `readlinkat`/`faccessat` content FD resolution without JVM File/Stream churn
 * - Branchless ASCII video extension matching
 */
@Suppress("TooManyFunctions")
object NativePerfBridge {
  private const val TAG = "mpvKtNative"

  val isNativeLoaded: Boolean = try {
    System.loadLibrary("mpvkt_native")
    true
  } catch (t: Throwable) {
    Log.w(TAG, "libmpvkt_native not loaded; using JVM fallback: ${t.message}")
    false
  }

  val hardwareProfile: NativeHardwareProfile by lazy {
    if (isNativeLoaded) {
      runCatching {
        val raw = nativeProbeHardware()
        if (raw.size >= 4) {
          NativeHardwareProfile(
            totalRamMiB = raw[0].coerceAtLeast(1024L),
            totalCores = raw[1].toInt().coerceAtLeast(2),
            perfCores = raw[2].toInt().coerceAtLeast(1),
            simdFlags = raw[3],
          )
        } else {
          fallbackProfile()
        }
      }.getOrElse { fallbackProfile() }
    } else {
      fallbackProfile()
    }
  }

  private fun fallbackProfile(): NativeHardwareProfile {
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
    return NativeHardwareProfile(
      totalRamMiB = 4096L,
      totalCores = cores,
      perfCores = cores,
      simdFlags = 0L,
    )
  }

  fun beginPlaybackBoost(targetFrameIntervalNs: Long = 15_151_515L): Long {
    if (!isNativeLoaded) return 0L
    return runCatching { nativeBeginPlaybackBoost(targetFrameIntervalNs) }.getOrDefault(0L)
  }

  fun updateTargetFrameDuration(handle: Long, targetFrameIntervalNs: Long) {
    if (!isNativeLoaded || handle == 0L || targetFrameIntervalNs <= 1_000_000L) return
    runCatching { nativeUpdateTargetDuration(handle, targetFrameIntervalNs) }
  }

  fun reportActualFrameDuration(handle: Long, actualFrameNs: Long) {
    if (!isNativeLoaded || handle == 0L || actualFrameNs <= 0L) return
    runCatching { nativeReportActualDuration(handle, actualFrameNs) }
  }

  fun endPlaybackBoost(handle: Long) {
    if (!isNativeLoaded) return
    runCatching { nativeEndPlaybackBoost(handle) }
  }

  fun resolveFdPath(fd: Int): String? {
    if (!isNativeLoaded || fd < 0) return null
    return runCatching { nativeResolveFdPath(fd) }.getOrNull()
  }

  fun isVideoFilename(name: String): Boolean {
    if (!isNativeLoaded) return false
    return runCatching { nativeIsVideoFilename(name) }.getOrDefault(false)
  }

  @JvmStatic
  private external fun nativeProbeHardware(): LongArray

  @JvmStatic
  private external fun nativeBeginPlaybackBoost(targetFrameNs: Long): Long

  @JvmStatic
  private external fun nativeUpdateTargetDuration(handle: Long, targetFrameNs: Long)

  @JvmStatic
  private external fun nativeReportActualDuration(handle: Long, actualFrameNs: Long)

  @JvmStatic
  private external fun nativeEndPlaybackBoost(handle: Long)

  @JvmStatic
  private external fun nativeResolveFdPath(fd: Int): String?

  @JvmStatic
  private external fun nativeIsVideoFilename(name: String): Boolean
}
