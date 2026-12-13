package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.db.entity.LyfclawSnapshotCacheEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快照缓存指纹判定的回归矩阵（2026-12-14 历史回拉按需拉取）。
 *
 * 钉住口径：指纹 = (updated_at, message_count, turn_count) + 过滤版本。
 * 任一变化 ⇒ 缓存失效重拉；分支切换不在指纹里（只 bump rev），由调用方 force 绕过。
 */
class LyfclawSnapshotCacheTest {

    private val filterVersion = 1

    private fun cache(
        updatedAt: Double = 1797201446.1,
        messageCount: Int = 1117,
        turnCount: Int = 32,
        filterVersion: Int = this.filterVersion,
    ) = LyfclawSnapshotCacheEntity(
        sessionId = "bot:lb_x:conv:dm-y",
        botId = "lb_x",
        updatedAt = updatedAt,
        messageCount = messageCount,
        turnCount = turnCount,
        filterVersion = filterVersion,
        snapshotJson = "{}",
    )

    private fun summary(
        updatedAt: Double = 1797201446.1,
        messageCount: Int = 1117,
        turnCount: Int = 32,
    ) = Triple(updatedAt, messageCount, turnCount)

    private fun matches(
        cached: LyfclawSnapshotCacheEntity,
        current: Triple<Double, Int, Int>,
    ): Boolean = cached.filterVersion == filterVersion &&
        cached.updatedAt == current.first &&
        cached.messageCount == current.second &&
        cached.turnCount == current.third

    @Test
    fun `指纹完全一致 - 命中缓存`() {
        assertTrue(matches(cache(), summary()))
    }

    @Test
    fun `updated_at 变化 - 失效`() {
        assertFalse(matches(cache(), summary(updatedAt = 1797202000.0)))
    }

    @Test
    fun `message_count 变化 - 失效`() {
        assertFalse(matches(cache(), summary(messageCount = 1118)))
    }

    @Test
    fun `turn_count 变化 - 失效`() {
        assertFalse(matches(cache(), summary(turnCount = 33)))
    }

    @Test
    fun `过滤版本不一致 - 失效（服务端过滤规则升级）`() {
        assertFalse(matches(cache(filterVersion = 0), summary()))
    }
}
