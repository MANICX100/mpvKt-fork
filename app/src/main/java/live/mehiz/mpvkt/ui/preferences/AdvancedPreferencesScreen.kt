package live.mehiz.mpvkt.ui.preferences

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.github.k1rakishou.fsaf.FileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.database.MpvKtDatabase
import live.mehiz.mpvkt.preferences.AdvancedPreferences
import live.mehiz.mpvkt.preferences.preference.collectAsState
import live.mehiz.mpvkt.presentation.Screen
import live.mehiz.mpvkt.presentation.components.ConfirmDialog
import live.mehiz.mpvkt.presentation.crash.CrashActivity
import live.mehiz.mpvkt.ui.utils.LocalBackStack
import live.mehiz.mpvkt.util.ConfigDirs
import me.zhanghai.compose.preference.Preference
import me.zhanghai.compose.preference.ProvidePreferenceLocals
import me.zhanghai.compose.preference.SwitchPreference
import me.zhanghai.compose.preference.TextFieldPreference
import me.zhanghai.compose.preference.TwoTargetIconButtonPreference
import org.koin.compose.koinInject
import java.io.File
import live.mehiz.mpvkt.preferences.preference.Preference as MpvPreference

@Serializable
object AdvancedPreferencesScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val context = LocalContext.current
    val backStack = LocalBackStack.current
    val preferences = koinInject<AdvancedPreferences>()
    val fileManager = koinInject<FileManager>()
    val scope = rememberCoroutineScope()
    Scaffold(
      topBar = {
        TopAppBar(
          title = {
            Text(stringResource(R.string.pref_advanced))
          },
          navigationIcon = {
            IconButton(onClick = backStack::removeLastOrNull) {
              Icon(Icons.AutoMirrored.Default.ArrowBack, null)
            }
          },
        )
      },
    ) { padding ->
      ProvidePreferenceLocals {
        val locationPicker = rememberLauncherForActivityResult(
          ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
          if (uri == null) return@rememberLauncherForActivityResult

          val flags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
          context.contentResolver.takePersistableUriPermission(uri, flags)
          preferences.mpvConfStorageUri.set(uri.toString())
        }
        val mpvConfStorageLocation by preferences.mpvConfStorageUri.collectAsState()
        Column(
          Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(padding),
        ) {
          TwoTargetIconButtonPreference(
            title = { Text(stringResource(R.string.pref_advanced_mpv_conf_storage_location)) },
            summary = {
              if (mpvConfStorageLocation.isNotBlank()) {
                Text(getSimplifiedPathFromUri(mpvConfStorageLocation))
              }
            },
            onClick = { locationPicker.launch(null) },
            iconButtonIcon = { Icon(Icons.Default.Clear, null) },
            onIconButtonClick = { preferences.mpvConfStorageUri.delete() },
            iconButtonEnabled = mpvConfStorageLocation.isNotBlank(),
          )
          ConfigFileEditorPreference(
            title = stringResource(R.string.pref_advanced_mpv_conf),
            fileName = "mpv.conf",
            preference = preferences.mpvConf,
            storageLocation = mpvConfStorageLocation,
          )
          ConfigFileEditorPreference(
            title = stringResource(R.string.pref_advanced_input_conf),
            fileName = "input.conf",
            preference = preferences.inputConf,
            storageLocation = mpvConfStorageLocation,
          )
          val activity = LocalActivity.current
          val clipboard = LocalClipboardManager.current
          Preference(
            title = { Text(stringResource(R.string.pref_advanced_dump_logs_title)) },
            summary = { Text(stringResource(R.string.pref_advanced_dump_logs_summary)) },
            onClick = {
              val act = activity ?: return@Preference
              scope.launch(Dispatchers.IO) {
                val deviceInfo = CrashActivity.collectDeviceInfo()
                val logcat = CrashActivity.collectLogcat()
                val combined = CrashActivity.concatLogs(deviceInfo, null, logcat)
                withContext(Dispatchers.Main) {
                  clipboard.setText(AnnotatedString(combined))
                }
                CrashActivity.shareLogs(deviceInfo, null, logcat, act)
              }
            },
          )
          val verboseLogging by preferences.verboseLogging.collectAsState()
          SwitchPreference(
            value = verboseLogging,
            onValueChange = preferences.verboseLogging::set,
            title = { Text(stringResource(R.string.pref_advanced_verbose_logging_title)) },
            summary = { Text(stringResource(R.string.pref_advanced_verbose_logging_summary)) },
          )
          var isConfirmDialogShown by remember { mutableStateOf(false) }
          val mpvKtDatabase = koinInject<MpvKtDatabase>()
          Preference(
            title = { Text(stringResource(R.string.pref_advanced_clear_playback_history)) },
            onClick = { isConfirmDialogShown = true },
          )
          if (isConfirmDialogShown) {
            ConfirmDialog(
              stringResource(R.string.pref_advanced_clear_playback_history_confirm_title),
              stringResource(R.string.pref_advanced_clear_playback_history_confirm_subtitle),
              onConfirm = {
                isConfirmDialogShown = false
                scope.launch(Dispatchers.IO) {
                  mpvKtDatabase.videoDataDao().clearAllPlaybackStates()
                  withContext(Dispatchers.Main) {
                    Toast.makeText(
                      context,
                      context.getString(R.string.pref_advanced_cleared_playback_history),
                      Toast.LENGTH_SHORT,
                    ).show()
                  }
                }
              },
              onCancel = { isConfirmDialogShown = false },
            )
          }
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_advanced_clear_mpv_conf_cache)) },
            onClick = {
              scope.launch(Dispatchers.IO) {
                fileManager.deleteContent(fileManager.fromPath(ConfigDirs.configPath(context)))
                withContext(Dispatchers.Main) {
                  Toast.makeText(
                    context,
                    context.getString(R.string.pref_advanced_cleared_mpv_conf_cache),
                    Toast.LENGTH_SHORT,
                  ).show()
                }
              }
            },
          )
          Preference(
            title = { Text(text = stringResource(id = R.string.pref_advanced_clear_fonts_cache)) },
            onClick = {
              scope.launch(Dispatchers.IO) {
                fileManager.deleteContent(fileManager.fromPath(ConfigDirs.cachePath(context)))
                withContext(Dispatchers.Main) {
                  Toast.makeText(
                    context,
                    context.getString(R.string.pref_advanced_cleared_fonts_cache),
                    Toast.LENGTH_SHORT,
                  ).show()
                }
              }
            },
          )
        }
      }
    }
  }
}

@Composable
private fun ConfigFileEditorPreference(
  title: String,
  fileName: String,
  preference: MpvPreference<String>,
  storageLocation: String,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var content by remember { mutableStateOf(preference.get()) }
  LaunchedEffect(storageLocation) {
    if (storageLocation.isBlank()) return@LaunchedEffect
    val loaded = withContext(Dispatchers.IO) {
      readConfFromTree(context, storageLocation, fileName)
    }
    if (loaded != null) {
      preference.set(loaded)
      content = loaded
    }
  }
  TextFieldPreference(
    value = content,
    onValueChange = { content = it },
    title = { Text(title) },
    textField = { value, onValueChange, onOk ->
      OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        maxLines = Int.MAX_VALUE,
        keyboardActions = KeyboardActions(onDone = { onOk() }),
      )
    },
    textToValue = { text ->
      preference.set(text)
      scope.launch(Dispatchers.IO) {
        runCatching {
          File(ConfigDirs.configPath(context), fileName).writeText(text)
          if (storageLocation.isNotBlank()) {
            writeConfToTree(context, storageLocation, fileName, text)
          }
        }
      }
      text
    },
    summary = { if (content.isNotBlank()) Text(content.lines().firstOrNull().orEmpty()) },
  )
}

private fun readConfFromTree(
  context: Context,
  treeUriString: String,
  fileName: String,
): String? = runCatching {
  val uri = DocumentFile.fromTreeUri(context, treeUriString.toUri())
    ?.findFile(fileName)?.uri ?: return@runCatching null
  context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
}.getOrNull()

private fun writeConfToTree(
  context: Context,
  treeUriString: String,
  fileName: String,
  content: String,
) {
  val tree = DocumentFile.fromTreeUri(context, treeUriString.toUri()) ?: return
  val existing = tree.findFile(fileName)
  val uri = if (existing == null) {
    val conf = tree.createFile("text/plain", fileName) ?: return
    conf.renameTo(fileName)
    conf.uri
  } else {
    existing.uri
  }
  context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
    out.write(content.toByteArray())
    out.flush()
  }
}

fun getSimplifiedPathFromUri(uri: String): String {
  return Environment.getExternalStorageDirectory().canonicalPath + "/" + Uri.decode(uri).substringAfterLast(":")
}
