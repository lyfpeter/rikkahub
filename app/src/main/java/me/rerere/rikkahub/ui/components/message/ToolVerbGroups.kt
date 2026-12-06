package me.rerere.rikkahub.ui.components.message

/**
 * 工具任务的动词分组（2026-12-06 任务链三端对齐；与 Web 端
 * web-shared/packages/shared/src/chat/toolVerbGroups.ts 同一语义与映射）。
 *
 * 折叠摘要不逐条列工具名，而是按「干了哪几类事」归组——
 * 「跑了命令、读了文件、搜了网页」。
 */
private val TOOL_VERB_GROUPS: Map<String, String> = mapOf(
    "bash" to "跑了命令", "shell" to "跑了命令", "exec_bash" to "跑了命令",
    "bash_job" to "跑了命令", "code_exec" to "跑了命令",
    "read" to "读了文件", "file_read" to "读了文件", "write" to "写了文件", "edit" to "改了文件",
    "delete_file" to "清理了文件", "search_files" to "搜了本地文件", "filesystem" to "操作了文件",
    "web_search" to "搜了网页", "search" to "搜了网页", "news_fetch" to "抓了新闻",
    "webfetch" to "读了网页", "web_fetch" to "读了网页", "webextract" to "提取了网页正文",
    "browser" to "浏览了网页", "browser_open" to "打开了网页", "browser_extract" to "提取了网页内容",
    "image_generate" to "生成了图片", "video_generate" to "生成了视频",
    "vision_analyze" to "看了图片", "video_analyze" to "看了视频",
    "web_x_tweets" to "查了 X 帖子", "web_x_status" to "查了 X 状态",
    "todo" to "更新了任务计划", "plan_task" to "做了任务规划",
    "flow" to "编排了工作流", "flow_gate" to "过了质量门",
    "memory" to "翻了记忆", "semantic_memory_search" to "语义搜了记忆",
    "session_search" to "查了历史会话", "tool_search" to "找了工具",
    "send_file" to "发了文件", "send_image" to "发了图片", "send_voice" to "发了语音",
    "send_card" to "发了卡片", "send_to_user" to "发了消息", "text_to_speech" to "合成了语音",
    "delegate" to "派了子任务", "subagent_control" to "调度了子Agent",
    "longwriter" to "写了长文", "generate_document" to "生成了文档", "feishu_doc" to "读了飞书文档",
    "skill_manage" to "管理了技能", "skill_install" to "装了技能包", "skill_remove" to "卸了技能包",
    "weather" to "查了天气", "date_lunar" to "查了农历",
    "report_progress" to "汇报过进度", "ask_user_question" to "问过用户",
    "tool_call" to "调了工具", "call_tool" to "调了工具",
)

/** 中文显示名 → 动词组（metadata.displayName 首段即工具显示名） */
private val BY_DISPLAY_NAME: Map<String, String> = buildMap {
    TOOL_VERB_GROUPS.forEach { (name, group) ->
        put(name, group)
        put(DISPLAY_NAMES[name] ?: name, group)
    }
}

/** 高频显示名子表（与后端 tool_display_names 同源的高频子集） */
private val DISPLAY_NAMES: Map<String, String> = mapOf(
    "search" to "搜索信息", "web_search" to "搜索网页", "webfetch" to "读取网页", "web_fetch" to "读取网页",
    "bash" to "执行命令", "shell" to "执行命令", "exec_bash" to "执行命令", "code_exec" to "执行代码",
    "read" to "读取文件", "file_read" to "读取文件", "write" to "写入文件", "edit" to "修改文件",
    "delete_file" to "删除文件", "search_files" to "本地文件内容搜索", "filesystem" to "文件系统操作",
    "news_fetch" to "获取新闻", "webextract" to "批量提取网页正文", "browser" to "浏览网页",
    "browser_open" to "打开网页", "browser_extract" to "提取网页内容", "image_generate" to "生成图片",
    "video_generate" to "生成视频", "vision_analyze" to "图片理解", "video_analyze" to "视频理解",
    "web_x_tweets" to "查询 X 帖子", "web_x_status" to "查询 X 状态", "todo" to "更新任务计划",
    "plan_task" to "任务规划", "flow" to "工作流管理", "flow_gate" to "质量门管理", "memory" to "访问记忆",
    "semantic_memory_search" to "语义检索记忆", "session_search" to "检索会话",
    "tool_search" to "查找工具", "tool_call" to "调用工具",
    "send_file" to "发送文件", "send_image" to "发送图片", "send_voice" to "发送语音",
    "send_card" to "发送卡片", "send_to_user" to "发送消息给联系人", "text_to_speech" to "文本转语音",
    "delegate" to "子任务委派", "subagent_control" to "子Agent控制", "longwriter" to "长文本写作",
    "generate_document" to "生成文档", "feishu_doc" to "读取飞书文档", "weather" to "天气查询",
    "date_lunar" to "查询农历", "report_progress" to "汇报进度", "ask_user_question" to "向用户提问",
)

/**
 * 工具名列表 → 动词分组摘要。
 *
 * 同组去重、保首次出现顺序；≤2 类返回空（调用方回落计数文案——
 * 与企微/Web 端同一阈值语义，三端口径一致）。未知工具忽略。
 */
fun summarizeToolsByVerb(toolNames: List<String>): String {
    val groups = mutableListOf<String>()
    for (raw in toolNames) {
        val name = raw.trim()
        if (name.isEmpty()) continue
        val group = BY_DISPLAY_NAME[name] ?: continue
        if (group !in groups) groups.add(group)
    }
    if (groups.size <= 2) return ""
    return groups.take(6).joinToString("、")
}
