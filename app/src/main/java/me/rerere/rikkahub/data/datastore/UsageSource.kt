package me.rerere.rikkahub.data.datastore

/**
 * 请求用量的来源分类，按名称存进 `usage_record.source`。
 *
 * 原先定义在 `data/ai/UsageRecorder.kt`；客户端不再本地发起模型请求后该文件已删除，
 * 但统计页仍要按来源筛选历史流水，因此把枚举留在 datastore 下。
 */
enum class UsageSource {
    CHAT,
    COMPRESSION,
    TITLE,
    SUGGESTION,
    TRANSLATION,
    MEMORY,
    OCR,
}
