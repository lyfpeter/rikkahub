@file:Suppress("ktlint:standard:filename")

package me.rerere.rikkahub.service

/**
 * lyfclaw 输入框 `@` 文件提及的纯逻辑（直聊工作区文件引用，2026-12-07 Top4）。
 *
 * 与 web 端 `mentions.ts` 同一契约：
 * - 插入的 token 是 `@<工作区相对路径>`（短、可读、可删）；
 * - **展开只认「从菜单选过的」引用**：手打的 `@xxx` 不改写（避免邮箱、`@所有人`
 *   被误替换成路径）；
 * - token 边界收紧到「空白/行首 + 空白/行尾」，`a.txt` 不得命中 `a.txt.bak`。
 *
 * 移动端差异：光标操作经 [TextInputState] 包装（BasicTextField 内无公开
 * caret API 可纯函数化），这里只做确定性的字符串部分。
 */

/** 已选中的引用（发送时把 `@rel` 展开成绝对路径 `path`）。 */
data class LyfclawMentionRef(
    val rel: String,
    val path: String,
)

/** 查询词长度上限：超过就不是「在挑文件」，多半是长文本里恰好有个 `@`。 */
private const val MAX_QUERY_CHARS = 160

/**
 * 光标前的引用查询词；不在引用输入态 → null。
 *
 * 触发条件：`@` 的前一字符是行首或空白，且 `@` 到光标之间**没有空白**
 *（出现空白 = 用户在敲下一个词，建议弹层收起）。
 */
fun mentionQuery(text: String, caret: Int): String? {
    val pos = caret.coerceIn(0, text.length)
    val upto = text.substring(0, pos)
    val start = upto.lastIndexOf('@')
    if (start < 0) return null
    val before = if (start == 0) "" else upto[start - 1].toString()
    if (before.isNotEmpty() && !before[0].isWhitespace()) return null
    val query = upto.substring(start)
    if (query.any { it.isWhitespace() }) return null
    if (query.length > MAX_QUERY_CHARS) return null
    return query
}

/**
 * 选中后写回输入框：把整个 token（含 `@` 到下一个空白）替换成 `@rel` + 尾随空格
 *（已有空白不补，避免双空格）。
 */
fun applyMention(text: String, caret: Int, ref: LyfclawMentionRef): Pair<String, Int> {
    val pos = caret.coerceIn(0, text.length)
    val upto = text.substring(0, pos)
    val start = upto.lastIndexOf('@')
    require(start >= 0) { "applyMention called without active mention query" }
    // token 右端 = 光标起第一个空白（光标停在 token 中间时用）
    var end = pos
    while (end < text.length && !text[end].isWhitespace()) end++
    val rest = text.substring(end)
    val token = "@${ref.rel}"
    val sep = if (rest.isNotEmpty() && rest[0].isWhitespace()) "" else " "
    val next = text.substring(0, start) + token + sep + rest
    return next to (start + token.length + 1)
}

/**
 * 把用户**选过的**引用 token 展开成绝对路径（token 已被删/改则原样保留）。
 * 幂等：同一 rel 只展开第一次出现（多轮发送时重复调用不会二次改写）。
 */
fun expandMentions(text: String, refs: List<LyfclawMentionRef>): String {
    var out = text
    for (ref in refs) {
        val token = "@${ref.rel}"
        val start = out.indexOf(token)
        if (start < 0) continue
        val beforeOk = start == 0 || out[start - 1].isWhitespace()
        val endIdx = start + token.length
        val afterOk = endIdx == out.length || out[endIdx].isWhitespace()
        if (!beforeOk || !afterOk) continue
        out = out.substring(0, start) + ref.path + out.substring(endIdx)
    }
    return out
}
