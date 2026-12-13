package live.mehiz.mpvkt.ui.player

import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode

class PlayerObserver(
  private val activity: PlayerActivity,
) : MPV.EventObserver {

  @Suppress("EmptyFunctionBlock")
  override fun eventProperty(property: String) {
  }

  @Suppress("EmptyFunctionBlock")
  override fun eventProperty(property: String, value: Long) {
  }

  override fun eventProperty(property: String, value: Boolean) {
    if (property == "pause" || property == "eof-reached") {
      activity.runOnUiThread { activity.onObserverEvent(property, value) }
    }
  }

  override fun eventProperty(property: String, value: String) {
    if (property == "sid" || property == "secondary-sid" || property.startsWith("user-data/mpvkt/")) {
      activity.runOnUiThread { activity.onObserverEvent(property, value) }
    }
  }

  override fun eventProperty(property: String, value: Double) {
    if (property == "video-params/aspect" || property == "container-fps" || property == "speed") {
      activity.runOnUiThread { activity.onObserverEvent(property, value) }
    }
  }

  @Suppress("EmptyFunctionBlock")
  override fun eventProperty(property: String, value: MPVNode) {
  }

  override fun event(eventId: Int, data: MPVNode) {
    if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED ||
      eventId == MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART
    ) {
      activity.runOnUiThread { activity.event(eventId) }
    }
  }
}
