package live.mehiz.mpvkt.ui.player.controls.components.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.DecoderPreferences
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.preferences.preference.deleteAndGet
import live.mehiz.mpvkt.presentation.components.ExpandableCard
import live.mehiz.mpvkt.presentation.components.SliderItem
import live.mehiz.mpvkt.ui.player.Debanding
import live.mehiz.mpvkt.ui.player.MpvEngine
import live.mehiz.mpvkt.ui.player.VideoFilters
import live.mehiz.mpvkt.ui.player.controls.CARDS_MAX_WIDTH
import live.mehiz.mpvkt.ui.player.controls.panelCardsColors
import live.mehiz.mpvkt.ui.theme.spacing
import me.zhanghai.compose.preference.FooterPreference
import me.zhanghai.compose.preference.ProvidePreferenceLocals
import org.koin.compose.koinInject
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun VideoSettingsFiltersCard(
  modifier: Modifier = Modifier,
) {
  val decoderPreferences = koinInject<DecoderPreferences>()
  var isExpanded by remember { mutableStateOf(true) }

  ExpandableCard(
    isExpanded = isExpanded,
    onExpand = { isExpanded = !isExpanded },
    title = {
      Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
      ) {
        Icon(Icons.Default.Tune, null)
        Text(stringResource(R.string.player_sheets_filters_title))
      }
    },
    colors = panelCardsColors(),
    modifier = modifier.widthIn(max = CARDS_MAX_WIDTH),
  ) {
    ProvidePreferenceLocals {
      Column {
        TextButton(
          onClick = {
            val resetSharpen = decoderPreferences.sharpenFilter.deleteAndGet()
            MpvEngine.setPropertyFloat("sharpen", resetSharpen)
            val canDumb = resetSharpen <= 0f && decoderPreferences.debanding.get() != Debanding.GPU
            MpvEngine.setOptionString("gpu-dumb-mode", if (canDumb) "yes" else "no")
            VideoFilters.entries.forEach {
              MpvEngine.setPropertyInt(it.mpvProperty, it.preference(decoderPreferences).deleteAndGet())
            }
          },
        ) {
          Text(text = stringResource(id = R.string.generic_reset))
        }

        val sharpenValue by decoderPreferences.sharpenFilter.collectAsState()
        SliderItem(
          label = stringResource(R.string.player_sheets_filters_sharpen),
          value = sharpenValue,
          valueText = if (sharpenValue <= 0f) {
            stringResource(R.string.generic_disabled)
          } else {
            String.format(Locale.US, "%.2f", sharpenValue)
          },
          onChange = { raw ->
            val stepped = (raw * 20f).roundToInt() / 20f
            decoderPreferences.sharpenFilter.set(stepped)
            val canDumb = stepped <= 0f && decoderPreferences.debanding.get() != Debanding.GPU
            MpvEngine.setOptionString("gpu-dumb-mode", if (canDumb) "yes" else "no")
            MpvEngine.setPropertyFloat("sharpen", stepped)
          },
          max = 2f,
          min = 0f,
          steps = 39,
        )

        VideoFilters.entries.forEach { filter ->
          val value by filter.preference(decoderPreferences).collectAsState()
          SliderItem(
            label = stringResource(filter.titleRes),
            value = value,
            valueText = value.toString(),
            onChange = {
              filter.preference(decoderPreferences).set(it)
              MpvEngine.setPropertyInt(filter.mpvProperty, it)
            },
            max = 100,
            min = -100,
          )
        }

        FooterPreference(
          summary = {
            Text(text = stringResource(id = R.string.player_sheets_filters_warning))
          },
        )
      }
    }
  }
}
