package live.mehiz.mpvkt.ui.preferences

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.BuildConfig
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.presentation.crash.CrashActivity.Companion.collectDeviceInfo
import live.mehiz.mpvkt.ui.theme.spacing
import live.mehiz.mpvkt.ui.utils.LocalBackStack
import me.zhanghai.compose.preference.Preference
import me.zhanghai.compose.preference.ProvidePreferenceLocals

@Serializable
object AboutScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val backstack = LocalBackStack.current
    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text(text = stringResource(id = R.string.pref_about_title)) },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(imageVector = Icons.AutoMirrored.Default.ArrowBack, contentDescription = null)
            }
          },
        )
      },
    ) { paddingValues ->
      Column(
        modifier = Modifier
          .padding(paddingValues)
          .verticalScroll(rememberScrollState()),
      ) {
        Column(
          Modifier
            .fillMaxWidth()
            .padding(bottom = MaterialTheme.spacing.large),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Image(
            painterResource(id = R.drawable.ic_launcher_foreground),
            null,
            modifier = Modifier.size(160.dp),
          )
          Text(
            text = stringResource(id = R.string.app_name),
            style = MaterialTheme.typography.headlineSmall,
          )
        }
        HorizontalDivider()
        ProvidePreferenceLocals {
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_about_app_version)) },
            summary = {
              Text(
                text = stringResource(
                  id = R.string.pref_about_app_version_formatted,
                  BuildConfig.BUILD_TYPE.replaceFirstChar { it.uppercaseChar() },
                  BuildConfig.VERSION_NAME,
                ),
              )
            },
            onClick = {
              clipboard.setText(AnnotatedString(collectDeviceInfo()))
            },
          )
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_about_oss_libraries)) },
            onClick = { backstack.add(LibrariesScreen) },
          )
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_about_privacy_policy)) },
            onClick = {
              context.startActivity(
                Intent(
                  Intent.ACTION_VIEW,
                  context.getString(R.string.privacy_policy_url).toUri(),
                ),
              )
            },
          )
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_about_developer_website)) },
            onClick = {
              context.startActivity(
                Intent(
                  Intent.ACTION_VIEW,
                  context.getString(R.string.developer_website_url).toUri(),
                ),
              )
            },
          )
        }
        Column(
          Modifier
            .fillMaxWidth()
            .padding(MaterialTheme.spacing.medium),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = stringResource(id = R.string.pref_about_developer_credit),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = stringResource(id = R.string.pref_about_model_credit),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
        }
        Row(
          Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.Center,
        ) {
          IconButton(
            onClick = {
              context.startActivity(
                Intent(Intent.ACTION_VIEW, context.getString(R.string.github_repo_url).toUri()),
              )
            },
          ) {
            Icon(imageVector = GithubIcon, contentDescription = null)
          }
          IconButton(
            onClick = {
              context.startActivity(
                Intent(
                  Intent.ACTION_VIEW,
                  context.getString(R.string.developer_website_url).toUri(),
                ),
              )
            },
          ) {
            Icon(imageVector = Icons.Filled.Language, contentDescription = null)
          }
        }
      }
    }
  }
}

@Serializable
object LibrariesScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val backstack = LocalBackStack.current
    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text(text = stringResource(R.string.pref_about_oss_libraries)) },
          navigationIcon = {
            IconButton(onClick = backstack::removeLastOrNull) {
              Icon(imageVector = Icons.AutoMirrored.Default.ArrowBack, contentDescription = null)
            }
          },
        )
      },
    ) { paddingValues ->
      LibrariesContainer(modifier = Modifier.padding(paddingValues))
    }
  }
}

private val GithubIcon: ImageVector by lazy {
  ImageVector.Builder("Github", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) {
      moveTo(12f, 0.297f)
      curveTo(5.37f, 0.297f, 0f, 5.67f, 0f, 12.297f)
      curveTo(0f, 17.6f, 3.438f, 22.097f, 8.205f, 23.682f)
      curveTo(8.805f, 23.795f, 9.025f, 23.424f, 9.025f, 23.105f)
      curveTo(9.025f, 22.82f, 9.015f, 22.065f, 9.01f, 21.065f)
      curveTo(5.672f, 21.789f, 4.968f, 19.455f, 4.968f, 19.455f)
      curveTo(4.422f, 18.07f, 3.633f, 17.7f, 3.633f, 17.7f)
      curveTo(2.546f, 16.956f, 3.717f, 16.971f, 3.717f, 16.971f)
      curveTo(4.922f, 17.055f, 5.555f, 18.207f, 5.555f, 18.207f)
      curveTo(6.625f, 20.042f, 8.364f, 19.512f, 9.05f, 19.205f)
      curveTo(9.158f, 18.429f, 9.467f, 17.9f, 9.81f, 17.6f)
      curveTo(7.145f, 17.3f, 4.344f, 16.268f, 4.344f, 11.67f)
      curveTo(4.344f, 10.36f, 4.809f, 9.29f, 5.579f, 8.45f)
      curveTo(5.444f, 8.147f, 5.039f, 6.927f, 5.684f, 5.274f)
      curveTo(5.684f, 5.274f, 6.689f, 4.952f, 8.984f, 6.504f)
      curveTo(9.944f, 6.237f, 10.964f, 6.105f, 11.984f, 6.099f)
      curveTo(13.004f, 6.105f, 14.024f, 6.237f, 14.984f, 6.504f)
      curveTo(17.264f, 4.952f, 18.269f, 5.274f, 18.269f, 5.274f)
      curveTo(18.914f, 6.927f, 18.509f, 8.147f, 18.389f, 8.45f)
      curveTo(19.154f, 9.29f, 19.619f, 10.36f, 19.619f, 11.67f)
      curveTo(19.619f, 16.28f, 16.814f, 17.295f, 14.144f, 17.59f)
      curveTo(14.564f, 17.95f, 14.954f, 18.686f, 14.954f, 19.81f)
      curveTo(14.954f, 21.416f, 14.939f, 22.706f, 14.939f, 23.096f)
      curveTo(14.939f, 23.411f, 15.149f, 23.786f, 15.764f, 23.666f)
      curveTo(20.565f, 22.092f, 24f, 17.592f, 24f, 12.297f)
      curveTo(24f, 5.67f, 18.627f, 0.297f, 12f, 0.297f)
      close()
    }
  }.build()
}
