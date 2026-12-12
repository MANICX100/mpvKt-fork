package live.mehiz.mpvkt.ui.player

import dev.vivvvek.seeker.Segment
import `is`.xyz.mpv.MPVNode
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

data class TrackNode(
  val id: Int,
  val type: String,
  val title: String? = null,
  val lang: String? = null,
  val isSelected: Boolean = false,
  val mainSelection: Int = -1,
) {
  val isAudio: Boolean get() = type == "audio"
  val isSubtitle: Boolean get() = type == "sub"
}

/**
 * Extracts [TrackNode] entries directly from an mpv `track-list` [MPVNode] array,
 * avoiding `toJson()` serialization and `kotlinx.serialization` JSON re-parsing.
 */
fun MPVNode.toTrackList(): ImmutableList<TrackNode> {
  val items = asArray()?.takeIf { it.isNotEmpty() } ?: return persistentListOf()
  return buildList(items.size) {
    for (entry in items) {
      val id = entry["id"]?.asInt()?.toInt()
      val type = entry["type"]?.asString()
      if (id != null && type != null) {
        add(
          TrackNode(
            id = id,
            type = type,
            title = entry["title"]?.asString(),
            lang = entry["lang"]?.asString(),
            isSelected = entry["selected"]?.asBoolean() == true,
            mainSelection = entry["main-selection"]?.asInt()?.toInt() ?: -1,
          ),
        )
      }
    }
  }.toImmutableList()
}

/**
 * Extracts seeker [Segment]s directly from an mpv `chapter-list` [MPVNode] array.
 */
fun MPVNode.toChapterSegments(): ImmutableList<Segment> {
  val items = asArray()?.takeIf { it.isNotEmpty() } ?: return persistentListOf()
  return buildList(items.size) {
    for (entry in items) {
      val time = entry["time"]?.asDouble()?.toFloat() ?: entry["time"]?.asInt()?.toFloat()
      if (time != null) {
        add(Segment(entry["title"]?.asString().orEmpty(), time))
      }
    }
  }.toImmutableList()
}
