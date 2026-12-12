package live.mehiz.mpvkt.preferences.preference

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.BooleanPrimitive
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.FloatPrimitive
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.IntPrimitive
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.LongPrimitive
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.Object
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.StringPrimitive
import live.mehiz.mpvkt.preferences.preference.AndroidPreference.StringSetPrimitive

class AndroidPreferenceStore(
  context: Context,
  private val sharedPreferences: SharedPreferences = context.getSharedPreferences(
    "${context.packageName}_preferences",
    Context.MODE_PRIVATE,
  ),
) : PreferenceStore {

  private val _keyFlow = MutableSharedFlow<String?>(
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )

  // Keep a strong reference because SharedPreferences stores listeners in a WeakHashMap.
  private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key: String? ->
    _keyFlow.tryEmit(key)
  }

  private val keyFlow: Flow<String?> = _keyFlow.asSharedFlow()

  init {
    sharedPreferences.registerOnSharedPreferenceChangeListener(changeListener)
  }

  override fun getString(key: String, defaultValue: String): Preference<String> {
    return StringPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun getLong(key: String, defaultValue: Long): Preference<Long> {
    return LongPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun getInt(key: String, defaultValue: Int): Preference<Int> {
    return IntPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun getFloat(key: String, defaultValue: Float): Preference<Float> {
    return FloatPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> {
    return BooleanPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> {
    return StringSetPrimitive(sharedPreferences, keyFlow, key, defaultValue)
  }

  override fun <T> getObject(
    key: String,
    defaultValue: T,
    serializer: (T) -> String,
    deserializer: (String) -> T,
  ): Preference<T> {
    return Object(
      preferences = sharedPreferences,
      keyFlow = keyFlow,
      key = key,
      defaultValue = defaultValue,
      serializer = serializer,
      deserializer = deserializer,
    )
  }

  override fun getAll(): Map<String, *> {
    return sharedPreferences.all ?: emptyMap<String, Any>()
  }
}
