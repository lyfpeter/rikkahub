package me.rerere.rikkahub.data.datastore

import kotlin.uuid.Uuid

/**
 * 未选择模型时聊天/快速模型指向的「自动」占位 ID。
 *
 * 原先随 `DefaultProviders.kt` 一起定义；客户端不再内置任何提供商与模型后，
 * 该文件已删除，但这个占位 ID 仍要用于 [Settings] 的缺省值，因此单独留在这里。
 */
val DEFAULT_AUTO_MODEL_ID = Uuid.parse("b7055fb4-39f9-4042-a88a-0d80ed76cf08")
