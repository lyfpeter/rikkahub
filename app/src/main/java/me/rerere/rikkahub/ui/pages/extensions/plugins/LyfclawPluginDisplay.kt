package me.rerere.rikkahub.ui.pages.extensions.plugins

import androidx.annotation.StringRes
import me.rerere.rikkahub.R
import me.rerere.rikkahub.service.LyfclawPlugin

/** 插件在能力页上的展示状态；`enabled=null` 表示未覆盖、沿用平台默认。 */
enum class LyfclawPluginState { PlatformDefault, Overridden, Enabled, Disabled }

/**
 * 插件目录的展示名：取最后一个非空路径段，同时兼容 POSIX 与 Windows 分隔符。
 *
 * 空路径返回空串；只有分隔符的根路径回退到原值，避免展示成空白。
 */
fun displayName(sourceDir: String): String {
    val trimmed = sourceDir.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.split('/', '\\').lastOrNull { it.isNotBlank() } ?: trimmed
}

/** 当前有效开关值：`enabled=null` 时沿用平台默认（开启）。 */
fun effectiveEnabled(plugin: LyfclawPlugin): Boolean = plugin.enabled ?: true

/**
 * 状态文案依据：平台默认 > 已覆盖 > 已启用/已禁用。
 *
 * 完整的 `enabled` 原始值由调用方另行展示，避免把平台默认误称成用户显式启用。
 */
fun stateLabel(plugin: LyfclawPlugin): LyfclawPluginState = when {
    plugin.enabled == null -> LyfclawPluginState.PlatformDefault
    plugin.overridden -> LyfclawPluginState.Overridden
    plugin.enabled -> LyfclawPluginState.Enabled
    else -> LyfclawPluginState.Disabled
}

/** 按展示名或完整路径过滤，大小写不敏感；空 query 匹配全部。 */
fun matchesQuery(plugin: LyfclawPlugin, query: String): Boolean {
    val keyword = query.trim()
    if (keyword.isEmpty()) return true
    return displayName(plugin.sourceDir).contains(keyword, ignoreCase = true) ||
        plugin.sourceDir.contains(keyword, ignoreCase = true)
}

@StringRes
fun LyfclawPluginState.labelRes(): Int = when (this) {
    LyfclawPluginState.PlatformDefault -> R.string.lyfclaw_plugins_state_platform_default
    LyfclawPluginState.Overridden -> R.string.lyfclaw_plugins_state_overridden
    LyfclawPluginState.Enabled -> R.string.lyfclaw_plugins_state_enabled
    LyfclawPluginState.Disabled -> R.string.lyfclaw_plugins_state_disabled
}
