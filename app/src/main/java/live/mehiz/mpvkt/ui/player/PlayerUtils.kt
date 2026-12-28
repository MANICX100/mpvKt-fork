package live.mehiz.mpvkt.ui.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import `is`.xyz.mpv.Utils
import live.mehiz.mpvkt.util.NativePerfBridge
import kotlin.math.abs

internal fun Uri.openContentFd(context: Context): String? {
  val fd = context.contentResolver.openFileDescriptor(this, "r")?.detachFd() ?: return null
  return try {
    val realPath = NativePerfBridge.resolveFdPath(fd) ?: Utils.findRealPath(fd)
    realPath?.also {
      ParcelFileDescriptor.adoptFd(fd).close()
    } ?: "fdclose://$fd"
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

/**
 * Fast zero-regex replacement for `Utils.prettyTime(seconds, isSigned)` that formats
 * `[+|-][HH:]MM:SS` directly into a local `CharArray` without boxing or `String.format`.
 */
fun formatPrettyTime(seconds: Int, isSigned: Boolean = false): String {
  val total = abs(seconds)
  val hours = total / 3600
  val minutes = (total % 3600) / 60
  val secs = total % 60
  val buf = CharArray(16)
  var pos = 0
  if (isSigned) {
    buf[pos++] = if (seconds >= 0) '+' else '-'
  } else if (seconds < 0) {
    buf[pos++] = '-'
  }
  if (hours > 0) {
    if (hours >= 100) {
      val s = hours.toString()
      s.toCharArray(buf, pos)
      pos += s.length
    } else {
      buf[pos++] = ('0'.code + hours / 10).toChar()
      buf[pos++] = ('0'.code + hours % 10).toChar()
    }
    buf[pos++] = ':'
  }
  buf[pos++] = ('0'.code + minutes / 10).toChar()
  buf[pos++] = ('0'.code + minutes % 10).toChar()
  buf[pos++] = ':'
  buf[pos++] = ('0'.code + secs / 10).toChar()
  buf[pos++] = ('0'.code + secs % 10).toChar()
  return String(buf, 0, pos)
}
