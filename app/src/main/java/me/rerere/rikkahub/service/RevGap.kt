package me.rerere.rikkahub.service

/**
 * 修订号跳号判定（纯函数，供订阅流「跳号 ⇒ 全量回拉而非补洞」复用）。
 *
 * 服务端 `sessions.rev`（消息插入触发器自增）随 snapshot 事件下发：
 * - 新 rev 比上次大 ≥2 ⇒ 中间有帧丢失（SSE 断流）；
 * - 新 rev 比上次小 ⇒ 服务端换库/重置；
 * 两种情况客户端都不做增量补洞，直接全量回拉。rev<=0（旧服务端读不到）
 * 不参与判定。
 *
 * [lastSeen] 是调用方自持的「上次看到的 rev」（无锁：单收集协程内使用）。
 * 返回 (updatedLastSeen, jumped)。
 */
fun detectRevGap(lastSeen: Long, rev: Long): Pair<Long, Boolean> {
    if (rev <= 0L) return lastSeen to false
    if (lastSeen <= 0L) return rev to false
    val jumped = rev - lastSeen >= 2 || rev < lastSeen
    return rev to jumped
}
