package me.rerere.rikkahub.service

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/**
 * 快照 / node_update 的 **node 级聚合**（2026-12-13 历史回拉刷屏修复）。
 *
 * 钉住形状漂移：服务端实时 node_update 一轮只装配**一条** assistant
 * （`build_assistant_message`：tool/media/text 全在一个 parts 列表），而历史
 * 快照由 `group_messages_as_nodes` 从 DB 扁平行重建——runner 逐迭代 flush 的
 * 每个 tool 行 / 中间正文行各自成一条 UIMessage。客户端原先逐条转候选
 * （`nodeAssistantCandidates`），一轮 3 迭代 = 4-5 条独立气泡：bash 卡、
 * send_file 卡×3、最终回复，中间过程全部裸露成聊天记录。
 *
 * 规则（对齐实时形状 `tool parts → media parts → text`）：
 * - node 内所有 assistant 消息聚为**一条**：tool parts 依序收集（含重复，
 *   与旧逐条路径兼容去重签名——历史上同轮 flush 可能重复同名调用）；
 * - 多段正文：丢弃被同批更长正文**完全包含**的中间态（续写累积段），保留
 *   最长终稿；多段不互相包含时按序拼接（信息不丢）；
 * - reasoning parts 保留末段（终稿推理）；
 * - user 消息不受影响（独立成候选）；
 * - node 内无 assistant 或聚合后无有效 part → 该 node 无 assistant 候选。
 *
 * 纯函数、无状态：`collectSnapshotMessages` / `nodeAssistantCandidates` /
 * `fetchAndMergePendingMessages` 三条路径共用，不许再造第二份口径。
 */
internal object LyfclawNodeAggregate {

    /**
     * 一个 node（`{ messages: [...] }`）→ 候选列表：
     * user 消息按序直出；所有 assistant 消息聚合成单条（epoch 取 node 内最大，
     * 保证水位向前推进不被中间态行锚住）。
     */
    fun candidates(
        node: JsonObject?,
        mapPart: (JsonObject) -> UIMessagePart?,
        parseEpoch: (String?) -> Double?,
        isMeaningful: (List<UIMessagePart>) -> Boolean,
        log: (String) -> Unit = {},
        nodeSource: NodeSource? = null,
    ): List<LyfclawCandidate> {
        val messages = node?.get("messages")?.jsonArray ?: return emptyList()
        // node 级身份（含 conv 键与 seq）：node id 缺失 / 形状漂移 → null（回退路径）。
        // 身份只是附加数据，不改变聚合行为（任务 rikka-identity-dedup S2）。
        val nodeIdRaw = node?.get("id")?.jsonPrimitive?.contentOrNull
        val nodeIdentity = nodeSource?.let { LyfclawMessageIdParser.fromNodeId(nodeIdRaw, it) }
        val out = mutableListOf<LyfclawCandidate>()
        var pendingAssistant = mutableListOf<JsonObject>()
        var pendingEpoch: Double? = null

        fun flushAssistant() {
            val msgs = pendingAssistant
            pendingAssistant = mutableListOf()
            val maxEpoch = pendingEpoch
            pendingEpoch = null
            if (msgs.isEmpty() || maxEpoch == null) return
            aggregate(msgs, mapPart, parseEpoch)?.let { parts ->
                if (isMeaningful(parts)) {
                    // 聚合身份：node 级优先（快照重拉 key 稳定）；node id 缺失时退到
                    // 成员行 id 集合（快照域）。两者皆无 → null（调用方走内容签名回退）。
                    val memberIds = msgs.mapNotNull {
                        LyfclawMessageIdParser.fromMessageId(it["id"]?.jsonPrimitive?.contentOrNull)
                            ?.memberRowIds?.singleOrNull()
                    }.toSet()
                    val identity = nodeIdentity
                        ?: memberIds.takeIf { it.isNotEmpty() }
                            ?.let { LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.NODE_AGG, "agg:${it.sorted()}") }
                    out.add(LyfclawCandidate(
                        epoch = maxEpoch,
                        message = UIMessage(
                            id = Uuid.random(),
                            role = MessageRole.ASSISTANT,
                            parts = parts,
                            createdAt = epochToInstant(maxEpoch),
                        ),
                        identity = identity?.copy(memberRowIds = memberIds),
                    ))
                }
            }
        }

        for (el in messages) {
            val msg = el as? JsonObject ?: continue
            when (msg["role"]?.jsonPrimitive?.contentOrNull) {
                "user" -> {
                    flushAssistant()
                    val rawParts = msg["parts"]?.jsonArray
                    if (rawParts == null) {
                        log("user 消息缺 parts 字段，跳过（createdAt=${msg["createdAt"]}）")
                        continue
                    }
                    val parts = rawParts.mapNotNull { (it as? JsonObject)?.let(mapPart) }
                    val epoch = parseEpoch(msg["createdAt"]?.jsonPrimitive?.contentOrNull)
                    if (epoch == null) {
                        log("user 消息 createdAt 无法解析，跳过（createdAt=${msg["createdAt"]}）")
                        continue
                    }
                    // 纯附件用户消息（如只发了一张服务端工作区图片，移动端无 URL 可映射）
                    // 原先被 isMeaningful 整条丢弃 ⇒ 界面只剩答案没有提问。
                    // 这里降级为占位文本，保住提问的位置与顺序。
                    val finalParts = if (isMeaningful(parts)) {
                        parts
                    } else {
                        val placeholder = attachmentPlaceholders(rawParts)
                        if (placeholder.isEmpty()) {
                            log("user 消息无有效内容，跳过（createdAt=${msg["createdAt"]}）")
                        } else {
                            log("user 消息附件不可渲染，降级为占位文本（createdAt=${msg["createdAt"]}）")
                        }
                        placeholder
                    }
                    if (finalParts.isEmpty()) continue
                    out.add(LyfclawCandidate(
                        epoch = epoch,
                        message = UIMessage(
                            id = Uuid.random(),
                            role = MessageRole.USER,
                            parts = finalParts,
                            createdAt = epochToInstant(epoch),
                        ),
                        // 快照行 id（A 域）；实时帧的 msg_user_N 解析为 null → 回退
                        identity = LyfclawMessageIdParser.fromMessageId(
                            msg["id"]?.jsonPrimitive?.contentOrNull,
                        ),
                    ))
                }
                "assistant" -> {
                    val epoch = parseEpoch(msg["createdAt"]?.jsonPrimitive?.contentOrNull)
                    pendingAssistant.add(msg)
                    if (epoch != null) {
                        pendingEpoch = if (pendingEpoch == null) {
                            epoch
                        } else {
                            maxOf(pendingEpoch!!, epoch)
                        }
                    }
                }
                // tool 角色行不会出现在 node_update/快照 messages 里（服务端已并入
                // assistant part），出现也忽略——不猜形状。
                else -> Unit
            }
        }
        flushAssistant()
        return out
    }

    /** node 内全部 assistant 消息 → 单条 parts（tool → media → 终稿 text）。 */
    private fun aggregate(
        msgs: List<JsonObject>,
        mapPart: (JsonObject) -> UIMessagePart?,
        parseEpoch: (String?) -> Double?,
    ): List<UIMessagePart>? {
        val toolParts = mutableListOf<UIMessagePart>()
        val mediaParts = mutableListOf<UIMessagePart>()
        val reasoningParts = mutableListOf<UIMessagePart>()
        // 中间态正文：按出现顺序记录，稍后丢弃被更长文本完全覆盖的段
        val textParts = mutableListOf<UIMessagePart.Text>()
        for (msg in msgs) {
            val parts = msg["parts"]?.jsonArray ?: continue
            for (pEl in parts) {
                val part = (pEl as? JsonObject)?.let(mapPart) ?: continue
                when (part) {
                    is UIMessagePart.Tool -> toolParts.add(part)
                    is UIMessagePart.Text -> textParts.add(part)
                    is UIMessagePart.Reasoning -> reasoningParts.add(part)
                    // image/video/audio/document：出站媒体（send_file/send_image）
                    is UIMessagePart.Image, is UIMessagePart.Video,
                    is UIMessagePart.Audio, is UIMessagePart.Document -> mediaParts.add(part)
                    // 其他未知类型（Search/ToolCall/ServerTool…）不进聚合——
                    // 服务端协议只会发上面几种，出现即形状漂移，宁缺毋滥
                    else -> Unit
                }
            }
        }
        if (toolParts.isEmpty() && mediaParts.isEmpty() && textParts.isEmpty() &&
            reasoningParts.isEmpty()
        ) {
            return null
        }
        val keptTexts = collapseContainedTexts(textParts)
        val finalParts = buildList {
            addAll(reasoningParts)
            addAll(toolParts)
            addAll(mediaParts)
            addAll(keptTexts)
        }
        return finalParts.ifEmpty { null }
    }

    /**
     * 全部 part 都被 [mapPart] 丢弃时的附件占位：按原始 part 类型给出
     * 「[图片]/[视频]/[语音]/[文件]」，非附件（空文本等）不给占位，返回空表。
     */
    private fun attachmentPlaceholders(rawParts: JsonArray): List<UIMessagePart> {
        val labels = rawParts.mapNotNull { el ->
            when ((el as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull) {
                "image" -> "[图片]"
                "video" -> "[视频]"
                "audio" -> "[语音]"
                "document" -> "[文件]"
                else -> null
            }
        }.distinct()
        return if (labels.isEmpty()) {
            emptyList()
        } else {
            listOf(UIMessagePart.Text(labels.joinToString(" ")))
        }
    }

    /**
     * 续写累积的中间态正文：同批里被更长文本**完全包含**的短段丢弃
     * （662/663 ⊂ 664 形态，与 [LyfclawMergeText] 归一化口径一致）。
     * 互不包含时全保留按序拼接。
     */
    private fun collapseContainedTexts(texts: List<UIMessagePart.Text>): List<UIMessagePart.Text> {
        if (texts.size <= 1) return texts
        val normalized = texts.map { LyfclawMergeText.normalize(it.text) }
        return texts.filterIndexed { i, part ->
            val cur = normalized[i]
            if (cur.isEmpty()) return@filterIndexed false
            normalized.withIndex().none { (j, other) ->
                j != i && other.length > cur.length && other.contains(cur)
            }
        }
    }

    // epoch → LocalDateTime 必须转**本地时区**：UIMessage.createdAt 无时区语义，
    // UI（toMessageTimeString）只格式化不做换算。此前写死 UTC ⇒ 同步回来的
    // 消息时间比本地慢 8 小时（北京 11:14 显示 03:14）；本地发送的消息走
    // Clock.System.now()（本地时区）正常，只有 lyfclaw 同步消息受影响。
    private fun epochToInstant(epoch: Double): kotlinx.datetime.LocalDateTime =
        Instant.fromEpochMilliseconds((epoch * 1000).toLong())
            .toLocalDateTime(TimeZone.currentSystemDefault())
}
