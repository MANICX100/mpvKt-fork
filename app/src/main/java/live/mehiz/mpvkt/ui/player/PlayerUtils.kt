package live.mehiz.mpvkt.ui.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import kotlinx.serialization.json.Json
import live.mehiz.mpvkt.util.NativePerfBridge

internal fun Uri.openContentFd(context: Context): String? {
  val fd = context.contentResolver.openFileDescriptor(this, "r")?.detachFd() ?: return null
  return try {
    val realPath = NativePerfBridge.resolveFdPath(fd) ?: Utils.findRealPath(fd)
    realPath?.also {
      ParcelFileDescriptor.adoptFd(fd).close()
    } ?: "fd://$fd"
  } catch (e: Exception) {
    runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
    Log.e(TAG, "Failed to resolve content FD", e)
    null
  }
}

internal fun Uri.resolveUri(context: Context): String? {
  val filepath = when (scheme) {
    "file" -> path
    "content" -> openContentFd(context)
    "data" -> "data://$schemeSpecificPart"
    in Utils.PROTOCOLS -> toString()
    else -> null
  }

  if (filepath == null) Log.e(TAG, "unknown scheme: $scheme")
  return filepath
}

internal val videoExtensions = setOf(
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

internal val audioExtensions = setOf(
  "3ga", "3ga2", "a52", "aac", "ac3", "adt", "adts", "aif", "aifc", "aiff", "alac",
  "amr", "ape", "au", "awb", "dsf", "dts", "dts-hd", "dtshd", "eac3", "f4a", "flac",
  "lpcm", "m1a", "m2a", "m4a", "mk3d", "mka", "mlp", "mp+", "mp1", "mp2", "mp3", "mpa",
  "mpc", "mpga", "mpp", "oga", "ogg", "opus", "pcm", "ra", "ram", "rax", "shn", "snd",
  "spx", "tak", "thd", "thd+ac3", "true-hd", "truehd", "tta", "wav", "weba", "wma", "wv",
  "wvp",
)

internal val imageExtensions = setOf(
  "apng", "bmp", "exr", "gif", "j2c", "j2k", "jfif", "jp2", "jpc", "jpe", "jpeg", "jpg",
  "jpg2", "png", "tga", "tif", "tiff", "webp",
)

inline fun <reified T> MPVNode.toObject(json: Json): T = json.decodeFromString<T>(toJson())
