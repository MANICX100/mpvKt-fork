package live.mehiz.mpvkt.ui.player

import android.graphics.Bitmap
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.propFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lifecycle-safe bridge to the active `mpv-android-lib:0.2.2` [MPV] instance.
 * Attached when [MPVView.initialize] runs and detached when [MPVView.destroy] completes,
 * eliminating stale static native handles while keeping property access zero-overhead.
 */
@Suppress("TooManyFunctions")
object MpvEngine {
  @Volatile
  private var activeMpv: MPV? = null

  private val nullBoolFlow = MutableStateFlow<Boolean?>(null)
  private val nullIntFlow = MutableStateFlow<Int?>(null)
  private val nullFloatFlow = MutableStateFlow<Float?>(null)
  private val nullDoubleFlow = MutableStateFlow<Double?>(null)
  private val nullStringFlow = MutableStateFlow<String?>(null)
  private val nullNodeFlow = MutableStateFlow<MPVNode?>(null)

  fun attach(mpv: MPV) {
    activeMpv = mpv
  }

  fun detach(mpv: MPV) {
    if (activeMpv === mpv) {
      activeMpv = null
    }
  }

  private inline fun <T> withMpv(block: (MPV) -> T): T? =
    activeMpv?.takeIf { it.isInitialized }?.let(block)

  fun command(vararg cmd: String) {
    withMpv { it.command(*cmd) }
  }

  fun commandNode(vararg cmd: String): MPVNode? = withMpv { it.commandNode(*cmd) }

  fun setOptionString(name: String, value: String): Int =
    withMpv { it.setOptionString(name, value) } ?: -1

  fun grabThumbnail(dimension: Int): Bitmap? = withMpv { it.grabThumbnail(dimension) }

  fun getPropertyInt(property: String): Int? = withMpv { it.getPropertyInt(property) }
  fun setPropertyInt(property: String, value: Int) {
    withMpv { it.setPropertyInt(property, value) }
  }

  fun getPropertyDouble(property: String): Double? = withMpv { it.getPropertyDouble(property) }
  fun setPropertyDouble(property: String, value: Double) {
    withMpv { it.setPropertyDouble(property, value) }
  }

  fun getPropertyBoolean(property: String): Boolean? = withMpv { it.getPropertyBoolean(property) }
  fun setPropertyBoolean(property: String, value: Boolean) {
    withMpv { it.setPropertyBoolean(property, value) }
  }

  fun getPropertyString(property: String): String? = withMpv { it.getPropertyString(property) }
  fun setPropertyString(property: String, value: String) {
    withMpv { it.setPropertyString(property, value) }
  }

  fun getPropertyFloat(property: String): Float? = withMpv { it.getPropertyFloat(property) }
  fun setPropertyFloat(property: String, value: Float) {
    withMpv { it.setPropertyFloat(property, value) }
  }

  fun getPropertyLong(property: String): Long? = withMpv { it.getPropertyLong(property) }
  fun setPropertyLong(property: String, value: Long) {
    withMpv { it.setPropertyLong(property, value) }
  }

  fun getPropertyNode(property: String): MPVNode? = withMpv { it.getPropertyNode(property) }
  fun setPropertyNode(property: String, node: MPVNode) {
    withMpv { it.setPropertyNode(property, node) }
  }

  fun observeProperty(property: String, format: Int) {
    withMpv { it.observeProperty(property, format) }
  }

  fun addObserver(observer: MPV.EventObserver) {
    activeMpv?.addObserver(observer)
  }

  fun removeObserver(observer: MPV.EventObserver) {
    activeMpv?.removeObserver(observer)
  }

  object PropBoolean {
    operator fun get(name: String): StateFlow<Boolean?> =
      activeMpv?.propFlow<Boolean>(name) ?: nullBoolFlow
  }

  object PropInt {
    operator fun get(name: String): StateFlow<Int?> =
      activeMpv?.propFlow<Int>(name) ?: nullIntFlow
  }

  object PropFloat {
    operator fun get(name: String): StateFlow<Float?> =
      activeMpv?.propFlow<Float>(name) ?: nullFloatFlow
  }

  object PropDouble {
    operator fun get(name: String): StateFlow<Double?> =
      activeMpv?.propFlow<Double>(name) ?: nullDoubleFlow
  }

  object PropString {
    operator fun get(name: String): StateFlow<String?> =
      activeMpv?.propFlow<String>(name) ?: nullStringFlow
  }

  object PropNode {
    operator fun get(name: String): StateFlow<MPVNode?> =
      activeMpv?.propFlow<MPVNode>(name) ?: nullNodeFlow
  }

  val propBoolean = PropBoolean
  val propInt = PropInt
  val propFloat = PropFloat
  val propDouble = PropDouble
  val propString = PropString
  val propNode = PropNode
}
