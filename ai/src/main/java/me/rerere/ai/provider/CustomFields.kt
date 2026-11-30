package me.rerere.ai.provider

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 请求级自定义请求头 / 请求体。
 *
 * 原先随 `Provider.kt` 一起放在执行栈里；客户端不再本地跑模型后，执行栈已删除，
 * 但 [ProviderSetting] 与 [Model] 仍要持久化并展示这两项用户配置，因此把纯数据类型留在这里。
 */
@Serializable
data class CustomHeader(
    val name: String,
    val value: String
)

@Serializable
data class CustomBody(
    val key: String,
    val value: JsonElement
)
