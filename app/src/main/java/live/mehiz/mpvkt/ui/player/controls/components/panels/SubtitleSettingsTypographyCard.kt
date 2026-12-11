package live.mehiz.mpvkt.ui.player.controls.components.panels

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.BorderStyle
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatClear
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.github.k1rakishou.fsaf.FileManager
import com.yubyf.truetypeparser.TTFFile
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.preferences.SubtitleJustification
import live.mehiz.mpvkt.preferences.SubtitlesPreferences
import live.mehiz.mpvkt.preferences.preference.deleteAndGet
import live.mehiz.mpvkt.presentation.components.ExpandableCard
import live.mehiz.mpvkt.presentation.components.ExposedTextDropDownMenu
import live.mehiz.mpvkt.presentation.components.SliderItem
import live.mehiz.mpvkt.ui.player.MpvEngine
import live.mehiz.mpvkt.ui.player.controls.CARDS_MAX_WIDTH
import live.mehiz.mpvkt.ui.player.controls.panelCardsColors
import live.mehiz.mpvkt.ui.theme.spacing
import me.zhanghai.compose.preference.ListPreference
import me.zhanghai.compose.preference.ListPreferenceType
import me.zhanghai.compose.preference.ProvidePreferenceLocals
import me.zhanghai.compose.preference.preferenceTheme
import org.koin.compose.koinInject

private val FONT_FILE_REGEX = Regex(".*\\.[ot]tf$", RegexOption.IGNORE_CASE)

@Composable
fun SubtitleSettingsTypographyCard(
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val preferences = koinInject<SubtitlesPreferences>()
  val fileManager = koinInject<FileManager>()
  var isExpanded by remember { mutableStateOf(true) }
  var fonts by remember {
    mutableStateOf<ImmutableList<String>>(persistentListOf(preferences.font.defaultValue()))
  }
  var fontsLoadingIndicator: (@Composable () -> Unit)? by remember {
    val indicator: (@Composable () -> Unit) = {
      CircularProgressIndicator(Modifier.size(32.dp))
    }
    mutableStateOf(indicator)
  }
  LaunchedEffect(Unit) {
    if (!preferences.fontsFolder.isSet()) {
      fontsLoadingIndicator = null
      return@LaunchedEffect
    }
    val loadedFonts = withContext(Dispatchers.IO) {
      val dir = fileManager.fromUri(preferences.fontsFolder.get().toUri()) ?: return@withContext emptyList()
      fileManager.listFiles(dir)
        .filter { fileManager.isFile(it) && FONT_FILE_REGEX.matches(fileManager.getName(it)) }
        .mapNotNull { file ->
          runCatching {
            fileManager.getInputStream(file)?.use { stream ->
              TTFFile.open(stream).families.values.firstOrNull()
            }
          }.getOrNull()
        }
        .distinct()
    }
    if (loadedFonts.isNotEmpty()) {
      fonts = (listOf(preferences.font.defaultValue()) + loadedFonts).distinct().toImmutableList()
    }
    fontsLoadingIndicator = null
  }

  ExpandableCard(
    isExpanded = isExpanded,
    onExpand = { isExpanded = !isExpanded },
    title = {
      Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
      ) {
        Icon(Icons.Default.FormatColorText, null)
        Text(stringResource(R.string.player_sheets_sub_typography_card_title))
      }
    },
    modifier = modifier.widthIn(max = CARDS_MAX_WIDTH),
    colors = panelCardsColors(),
  ) {
    Column {
      val isBold by MpvEngine.propBoolean["sub-bold"].collectAsState()
      val isItalic by MpvEngine.propBoolean["sub-italic"].collectAsState()
      val mpvJustify by MpvEngine.propString["sub-justify"].collectAsState()
      val justify by remember {
        derivedStateOf {
          SubtitleJustification.entries.firstOrNull { it.value == mpvJustify } ?: SubtitleJustification.Auto
        }
      }
      val font by MpvEngine.propString["sub-font"].collectAsState()
      val fontSize by MpvEngine.propInt["sub-font-size"].collectAsState()
      val mpvBorderStyle by MpvEngine.propString["sub-border-style"].collectAsState()
      val borderStyle by remember {
        derivedStateOf {
          SubtitlesBorderStyle.entries.firstOrNull { it.value == mpvBorderStyle }
            ?: SubtitlesBorderStyle.OutlineAndShadow
        }
      }
      val borderSize by MpvEngine.propInt["sub-outline-size"].collectAsState()
      val shadowOffset by MpvEngine.propInt["sub-shadow-offset"].collectAsState()
      Row(
        Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(start = MaterialTheme.spacing.extraSmall, end = MaterialTheme.spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconToggleButton(
          checked = isBold == true,
          onCheckedChange = {
            preferences.bold.set(it)
            MpvEngine.setPropertyBoolean("sub-bold", it)
          },
        ) {
          Icon(
            Icons.Default.FormatBold,
            null,
            modifier = Modifier.size(32.dp),
          )
        }
        IconToggleButton(
          checked = isItalic == true,
          onCheckedChange = {
            preferences.italic.set(it)
            MpvEngine.setPropertyBoolean("sub-italic", it)
          },
        ) {
          Icon(
            Icons.Default.FormatItalic,
            null,
            modifier = Modifier.size(32.dp),
          )
        }
        SubtitleJustification.entries.minus(SubtitleJustification.Auto).forEach { justification ->
          IconToggleButton(
            checked = justify == justification,
            onCheckedChange = {
              MpvEngine.setPropertyBoolean("sub-ass-justify", it)
              if (it) {
                preferences.justification.set(justification)
                MpvEngine.setPropertyString("sub-justify", justification.value)
              } else {
                preferences.justification.set(SubtitleJustification.Auto)
                MpvEngine.setPropertyString("sub-justify", SubtitleJustification.Auto.value)
              }
            },
          ) {
            Icon(justification.icon, null)
          }
        }
        Spacer(Modifier.weight(1f))
        TextButton(
          onClick = { resetTypography(preferences) },
        ) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Default.FormatClear, null)
            Text(stringResource(R.string.generic_reset))
          }
        }
      }
      Row(
        modifier = Modifier.padding(horizontal = MaterialTheme.spacing.medium),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          painterResource(R.drawable.outline_brand_family_24),
          null,
          modifier = Modifier.size(32.dp),
        )
        ExposedTextDropDownMenu(
          selectedValue = font ?: preferences.font.get(),
          options = fonts,
          label = stringResource(R.string.player_sheets_sub_typography_font),
          onValueChangedEvent = {
            preferences.font.set(it)
            MpvEngine.setPropertyString("sub-font", it)
          },
          leadingIcon = fontsLoadingIndicator,
        )
      }
      val resolvedFontSize = fontSize ?: preferences.fontSize.get()
      SliderItem(
        label = stringResource(R.string.player_sheets_sub_typography_font_size),
        max = 100,
        min = 1,
        value = resolvedFontSize,
        valueText = resolvedFontSize.toString(),
        onChange = {
          preferences.fontSize.set(it)
          MpvEngine.setPropertyInt("sub-font-size", it)
        },
      ) {
        Icon(Icons.Default.FormatSize, null)
      }
      ProvidePreferenceLocals(
        theme = preferenceTheme(iconContainerMinWidth = 64.dp),
      ) {
        ListPreference(
          borderStyle,
          onValueChange = {
            preferences.borderStyle.set(it)
            MpvEngine.setPropertyString("sub-border-style", it.value)
          },
          title = { Text(stringResource(R.string.player_sheets_subtitles_border_style)) },
          valueToText = { AnnotatedString(context.getString(it.titleRes)) },
          values = SubtitlesBorderStyle.entries,
          type = ListPreferenceType.DROPDOWN_MENU,
          summary = { Text(stringResource(borderStyle.titleRes)) },
          icon = { Icon(Icons.Default.BorderStyle, null) },
        )
      }
      val resolvedBorderSize = borderSize ?: preferences.borderSize.get()
      SliderItem(
        stringResource(R.string.player_sheets_sub_typography_border_size),
        value = resolvedBorderSize,
        valueText = resolvedBorderSize.toString(),
        onChange = {
          preferences.borderSize.set(it)
          MpvEngine.setPropertyInt("sub-outline-size", it)
        },
        max = 100,
        icon = { Icon(Icons.Default.BorderColor, null) },
      )
      val resolvedShadowOffset = shadowOffset ?: preferences.shadowOffset.get()
      SliderItem(
        stringResource(R.string.player_sheets_subtitles_shadow_offset),
        value = resolvedShadowOffset,
        valueText = resolvedShadowOffset.toString(),
        onChange = {
          preferences.shadowOffset.set(it)
          MpvEngine.setPropertyInt("sub-shadow-offset", it)
        },
        max = 100,
        icon = { Icon(painterResource(R.drawable.sharp_shadow_24), null) },
      )
    }
  }
}

fun resetTypography(preferences: SubtitlesPreferences) {
  MpvEngine.setPropertyBoolean("sub-bold", preferences.bold.deleteAndGet())
  MpvEngine.setPropertyBoolean("sub-italic", preferences.italic.deleteAndGet())
  MpvEngine.setPropertyBoolean("sub-ass-justify", preferences.overrideAssSubs.deleteAndGet())
  MpvEngine.setPropertyString("sub-justify", preferences.justification.deleteAndGet().value)
  MpvEngine.setPropertyString("sub-font", preferences.font.deleteAndGet())
  MpvEngine.setPropertyInt("sub-font-size", preferences.fontSize.deleteAndGet())
  MpvEngine.setPropertyInt("sub-border-size", preferences.borderSize.deleteAndGet())
  MpvEngine.setPropertyInt("sub-shadow-offset", preferences.shadowOffset.deleteAndGet())
  MpvEngine.setPropertyString("sub-border-style", preferences.borderStyle.deleteAndGet().value)
}

enum class SubtitlesBorderStyle(
  val value: String,
  @StringRes val titleRes: Int,
) {
  OutlineAndShadow("outline-and-shadow", R.string.player_sheets_subtitles_border_style_outline_and_shadow),
  OpaqueBox("opaque-box", R.string.player_sheets_subtitles_border_style_opaque_box),
  BackgroundBox("background-box", R.string.player_sheets_subtitles_border_style_background_box)
}
