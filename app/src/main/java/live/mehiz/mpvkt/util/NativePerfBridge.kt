package live.mehiz.mpvkt.util

import android.util.Log
import java.io.File

/**
 * Lightweight file entry returned by [NativePerfBridge.listDirectory], avoiding repeated
 * `File.isDirectory()` syscalls and lowercase string allocations during sorting.
 */
data class DirEntryItem(
  val name: String,
  val fullPath: String,
  val isDirectory: Boolean,
)

/**
 * Hardware profile probed natively by `libmpvkt_native.so` (Zig 0.16.0, -OReleaseFast).
 */
data class NativeHardwareProfile(
  val totalRamMiB: Long,
  val totalCores: Int,
  val perfCores: Int,
  val simdFlags: Long,
) {
  val demuxerMaxBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 192L * 1024L * 1024L
      totalRamMiB >= 4096L -> 128L * 1024L * 1024L
      totalRamMiB >= 2048L -> 64L * 1024L * 1024L
      else -> 32L * 1024L * 1024L
    }

  val demuxerMaxBackBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 64L * 1024L * 1024L
      totalRamMiB >= 4096L -> 48L * 1024L * 1024L
      else -> 24L * 1024L * 1024L
    }

  val vdQueueMaxBytes: Long
    get() = when {
      totalRamMiB >= 8192L -> 256L * 1024L * 1024L
      totalRamMiB >= 4096L -> 160L * 1024L * 1024L
      else -> 96L * 1024L * 1024L
    }

  val optimalLavcThreads: Int
    get() = totalCores.coerceIn(2, 12)
}

/**
 * JNI bridge to `libmpvkt_native.so` (built with Zig `-OReleaseFast`), providing:
 * - Zero-allocation hardware/CPU topology & ARM64 SIMD probing via raw Linux syscalls
 * - Minimum kernel timer slack (`PR_SET_TIMERSLACK=1`), multi-thread priority elevation, and
 *   Android ADPF (`APerformanceHintSession`) across UI + RenderThread + mpv worker threads
 * - Sequential VFS readahead (`posix_fadvise64`) and fast `readlinkat`/`faccessat` FD resolution
 * - Zero-stat Linux `getdents64` directory listing & case-insensitive sorting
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

  fun beginPlaybackBoost(targetFrameIntervalNs: Long = 16_666_667L): Long {
    if (!isNativeLoaded) return 0L
    return runCatching { nativeBeginPlaybackBoost(targetFrameIntervalNs) }.getOrDefault(0L)
  }

  fun refreshBoostThreads(handle: Long) {
    if (!isNativeLoaded) return
    runCatching { nativeRefreshBoostThreads(handle) }
  }

  fun updateTargetFrameDuration(handle: Long, targetFrameIntervalNs: Long) {
    if (!isNativeLoaded || handle == 0L || targetFrameIntervalNs <= 1_000_000L) return
    runCatching { nativeUpdateTargetDuration(handle, targetFrameIntervalNs) }
  }

  fun endPlaybackBoost(handle: Long) {
    if (!isNativeLoaded) return
    runCatching { nativeEndPlaybackBoost(handle) }
  }

  fun resolveFdPath(fd: Int): String? {
    if (!isNativeLoaded || fd < 0) return null
    return runCatching { nativeResolveFdPath(fd) }.getOrNull()
  }

  /**
   * Lists and sorts a directory (directories first, ASCII case-insensitive).
   * Returns `null` if the directory cannot be opened/read.
   */
  fun listDirectory(path: String): List<DirEntryItem>? {
    val nativeEntries = if (isNativeLoaded) runCatching { nativeListDirectory(path) }.getOrNull() else null
    if (nativeEntries != null) {
      val prefix = if (path.endsWith('/')) path else "$path/"
      return List(nativeEntries.size) { i ->
        val entry = nativeEntries[i]
        val name = entry.substring(1)
        DirEntryItem(name = name, fullPath = prefix + name, isDirectory = entry[0] == 'D')
      }
    }
    val dir = File(path)
    val files = if (dir.canRead() && dir.isDirectory) dir.listFiles() else null
    return files
      ?.map { DirEntryItem(name = it.name, fullPath = it.absolutePath, isDirectory = it.isDirectory) }
      ?.sortedWith(compareByDescending<DirEntryItem> { it.isDirectory }.thenBy { it.name.lowercase() })
  }

  @JvmStatic
  private external fun nativeProbeHardware(): LongArray

  @JvmStatic
  private external fun nativeBeginPlaybackBoost(targetFrameNs: Long): Long

  @JvmStatic
  private external fun nativeRefreshBoostThreads(handle: Long)

  @JvmStatic
  private external fun nativeUpdateTargetDuration(handle: Long, targetFrameNs: Long)

  @JvmStatic
  private external fun nativeEndPlaybackBoost(handle: Long)

  @JvmStatic
  private external fun nativeResolveFdPath(fd: Int): String?

  @JvmStatic
  private external fun nativeListDirectory(path: String): Array<String>?
}
