package live.mehiz.mpvkt.util

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Loads and caches downscaled video frame thumbnails for display in the folder browser.
 * Uses a byte-bounded LRU cache, bounded decoder concurrency, and in-flight deduplication
 * to prevent memory leaks and MediaCodec/MediaMetadataRetriever contention.
 */
object VideoThumbnailLoader {

  private const val THUMBNAIL_MAX_PX = 160
  private const val MAX_CACHE_KB = 16 * 1024 // 16 MiB hard cap
  private const val MAX_CONCURRENT_EXTRACTIONS = 2

  private val cacheSizeKb: Int = run {
    val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    min(maxMemKb / 16, MAX_CACHE_KB).coerceAtLeast(2 * 1024)
  }

  private val memoryCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
  }

  private val extractionSemaphore = Semaphore(MAX_CONCURRENT_EXTRACTIONS)
  private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

  /**
   * Loads a downscaled video frame thumbnail for the given file path.
   * Returns null if the file is not a video or the frame can't be extracted.
   */
  @Suppress("UnusedParameter")
  suspend fun loadThumbnail(context: Context, path: String): Bitmap? {
    val cached = memoryCache.get(path)?.takeUnless { it.isRecycled }
    if (cached != null) return cached

    val newDeferred = CompletableDeferred<Bitmap?>()
    val existing = inFlight.putIfAbsent(path, newDeferred)
    return if (existing != null) {
      existing.await()
    } else {
      decodeAndCache(path, newDeferred)
    }
  }

  private suspend fun decodeAndCache(path: String, deferred: CompletableDeferred<Bitmap?>): Bitmap? {
    return try {
      val bitmap = withContext(Dispatchers.IO) {
        extractionSemaphore.withPermit { extractScaledThumbnail(path) }
      }
      if (bitmap != null) {
        memoryCache.put(path, bitmap)
      }
      deferred.complete(bitmap)
      bitmap
    } catch (e: CancellationException) {
      deferred.complete(null)
      throw e
    } catch (e: Exception) {
      deferred.complete(null)
      null
    } finally {
      inFlight.remove(path, deferred)
    }
  }

  private fun extractScaledThumbnail(path: String): Bitmap? {
    val file = File(path)
    val isVideo = file.exists() && file.isFile && (
      (NativePerfBridge.isNativeLoaded && NativePerfBridge.isVideoFilename(file.name)) ||
        file.extension.lowercase() in videoExtensions
      )
    if (!isVideo) return null

    var retriever: MediaMetadataRetriever? = null
    return try {
      retriever = MediaMetadataRetriever()
      retriever.setDataSource(path)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        retriever.getScaledFrameAtTime(
          0,
          MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
          THUMBNAIL_MAX_PX,
          THUMBNAIL_MAX_PX,
        )
      } else {
        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let(::scaleDownAndRecycle)
      }
    } catch (e: Exception) {
      null
    } finally {
      try {
        retriever?.release()
      } catch (e: Exception) {
        // ignore
      }
    }
  }

  private fun scaleDownAndRecycle(source: Bitmap): Bitmap {
    val maxDim = maxOf(source.width, source.height)
    if (maxDim <= THUMBNAIL_MAX_PX || maxDim <= 0) return source
    val scale = THUMBNAIL_MAX_PX.toFloat() / maxDim
    val targetW = (source.width * scale).toInt().coerceAtLeast(1)
    val targetH = (source.height * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
    if (scaled !== source) {
      source.recycle()
    }
    return scaled
  }

  fun trimMemory(level: Int) {
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> memoryCache.evictAll()
      level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> memoryCache.trimToSize(cacheSizeKb / 2)
    }
  }

  /**
   * The set of video file extensions for O(1) lookup.
   */
  private val videoExtensions = setOf(
    "264", "265", "3g2", "3ga", "3gp", "3gp2", "3gpp", "3gpp2", "3iv", "amr", "asf",
    "asx", "av1", "avc", "avf", "avi", "bdm", "bdmv", "clpi", "cpi", "divx", "dv", "evo",
    "evob", "f4v", "flc", "fli", "flic", "flv", "gxf", "h264", "h265", "hdmov", "hdv",
    "hevc", "lrv", "m1u", "m1v", "m2t", "m2ts", "m2v", "m4u", "m4v", "mkv", "mod", "moov",
    "mov", "mp2", "mp2v", "mp4", "mp4v", "mpe", "mpeg", "mpeg2", "mpeg4", "mpg", "mpg4",
    "mpl", "mpls", "mpv", "mpv2", "mts", "mtv", "mxf", "mxu", "nsv", "nut", "ogg", "ogm",
    "ogv", "ogx", "qt", "qtvr", "rm", "rmj", "rmm", "rms", "rmvb", "rmx", "rv", "rvx",
    "sdp", "tod", "trp", "ts", "tsa", "tsv", "tts", "vc1", "vfw", "vob", "vro", "webm",
    "wm", "wmv", "wmx", "x264", "x265", "xvid", "y4m", "yuv",
  )

  /**
   * Returns true if the given file extension is a video file.
   */
  fun isVideoExtension(ext: String): Boolean = ext.lowercase() in videoExtensions
}
