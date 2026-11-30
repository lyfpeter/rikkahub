package me.rerere.rikkahub.data.model

/**
 * 后端会下发的内置工具名常量。
 *
 * 原先分别定义在本地工具实现里（`data/ai/tools/local/AskUserTool.kt` 与
 * `data/ai/tools/MemoryTools.kt`）；客户端不再本地执行工具后这些实现已删除，
 * 但消息渲染层仍需按工具名区分展示（问答卡片 / 记忆图标），因此把常量留在数据层。
 */
const val ASK_USER_TOOL_NAME = "ask_user"

object MemoryToolNames {
    const val READ = "memory_read"
    const val WRITE = "memory_write"
    const val STR_REPLACE = "memory_str_replace"
    const val APPEND = "memory_append"
    const val DELETE = "memory_delete"
    const val LIST = "memory_list"

    /** 会改动记忆库的工具 */
    val WRITES = setOf(WRITE, STR_REPLACE, APPEND, DELETE)
}
