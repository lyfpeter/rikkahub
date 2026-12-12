package me.rerere.rikkahub.ui.hooks

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

@Composable
fun rememberSharedPreferenceString(
    keyForString: String,
    defaultValue: String? = null
): MutableState<String?> {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE)
    }
    val stateFlow =
        remember(keyForString, defaultValue) { prefs.getStringFlowForKey(keyForString, defaultValue) }
    val state by stateFlow.collectAsStateWithLifecycle(prefs.getString(keyForString, defaultValue))
    val currentState = rememberUpdatedState(state)
    return remember {
        object : MutableState<String?> {
            override var value: String?
                get() = currentState.value
                set(value) {
                    prefs.edit { putString(keyForString, value) }
                }

            override fun component1(): String? = value
            override fun component2(): (String?) -> Unit = { value = it }
        }
    }
}

@Composable
fun rememberSharedPreferenceBoolean(
    keyForBoolean: String,
    defaultValue: Boolean = false
): MutableState<Boolean> {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE)
    }
    val stateFlow =
        remember(keyForBoolean, defaultValue) { prefs.getBooleanFlowForKey(keyForBoolean, defaultValue) }
    val state by stateFlow.collectAsStateWithLifecycle(prefs.getBoolean(keyForBoolean, defaultValue))
    val currentState = rememberUpdatedState(state)
    return remember {
        object : MutableState<Boolean> {
            override var value: Boolean
                get() = currentState.value
                set(value) {
                    prefs.edit { putBoolean(keyForBoolean, value) }
                }

            override fun component1(): Boolean = value
            override fun component2(): (Boolean) -> Unit = { value = it }
        }
    }
}

fun Context.writeStringPreference(key: String, value: String?) {
    getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE).edit {
        putString(key, value)
    }
}

fun Context.readStringPreference(key: String, defaultValue: String? = null): String? {
    return getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE).getString(key, defaultValue)
}

fun Context.writeBooleanPreference(key: String, value: Boolean) {
    getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE).edit {
        putBoolean(key, value)
    }
}

fun Context.readBooleanPreference(key: String, defaultValue: Boolean = false): Boolean {
    return getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE).getBoolean(key, defaultValue)
}

/**
 * lyfclaw 模式下每个 bot 固定只保留一个对话窗口：bot 标签 → 本地会话 id。
 * 首次访问时生成并记住，之后点抽屉里的 bot、冷启动都回到同一个对话。
 */
fun Context.getOrCreateLyfclawBotConversationId(botLabel: String): String {
    val key = "lyfclaw_bot_conversation:$botLabel"
    readStringPreference(key, null)?.let { return it }
    val id = kotlin.uuid.Uuid.random().toString()
    writeStringPreference(key, id)
    return id
}

/**
 * 已创建过的全部 lyfclaw bot 固定窗口映射（botLabel → 本地会话 id）。
 * 只枚举已存在的键（不创建）；启动时预取各窗口的历史用（离线缓存，M1）。
 */
fun Context.listLyfclawBotConversationIds(): Map<String, String> {
    val prefs = getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE)
    val out = LinkedHashMap<String, String>()
    for (key in prefs.all.keys) {
        if (!key.startsWith("lyfclaw_bot_conversation:")) continue
        val label = key.removePrefix("lyfclaw_bot_conversation:")
        if (label.isBlank()) continue
        val id = prefs.getString(key, null) ?: continue
        out[label] = id
    }
    return out
}

fun SharedPreferences.getStringFlowForKey(keyForString: String, defaultValue: String? = null) =
    callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (keyForString == key) {
                trySend(getString(key, defaultValue))
            }
        }
        registerOnSharedPreferenceChangeListener(listener)
        if (contains(keyForString)) {
            send(
                getString(
                    keyForString,
                    defaultValue
                )
            ) // if you want to emit an initial pre-existing value
        }
        awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
    }.buffer(Channel.UNLIMITED) // so trySend never fails

fun SharedPreferences.getBooleanFlowForKey(keyForBoolean: String, defaultValue: Boolean = false) =
    callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (keyForBoolean == key) {
                trySend(getBoolean(key, defaultValue))
            }
        }
        registerOnSharedPreferenceChangeListener(listener)
        if (contains(keyForBoolean)) {
            send(
                getBoolean(
                    keyForBoolean,
                    defaultValue
                )
            ) // if you want to emit an initial pre-existing value
        }
        awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
    }.buffer(Channel.UNLIMITED) // so trySend never fails
